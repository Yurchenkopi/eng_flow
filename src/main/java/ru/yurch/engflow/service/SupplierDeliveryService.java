package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.util.TreeMap;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.model.SupplierDeliveryLine;
import ru.yurch.engflow.repository.ProcurementRepository;
import ru.yurch.engflow.repository.SupplierDeliveryLineRepository;
import ru.yurch.engflow.repository.SupplierDeliveryRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;

@Service
@Transactional(readOnly = true)
public class SupplierDeliveryService {

    private final ru.yurch.engflow.security.CurrentUserService currentUser;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final SupplierDeliveryRepository deliveries;
    private final SupplierDeliveryLineRepository deliveryLines;
    private final ProcurementRepository procurements;
    private final ProductionBalance production;
    private final SupplierInvoiceLineRepository invoiceLines;

    public SupplierDeliveryService(
            ru.yurch.engflow.security.CurrentUserService currentUser,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            SupplierDeliveryRepository deliveries,
            SupplierDeliveryLineRepository deliveryLines,
            ProcurementRepository procurements,
            ProductionBalance production,
            SupplierInvoiceLineRepository invoiceLines) {
        this.currentUser = currentUser;
        this.jdbc = jdbc;
        this.deliveries = deliveries;
        this.deliveryLines = deliveryLines;
        this.procurements = procurements;
        this.production = production;
        this.invoiceLines = invoiceLines;
    }

    public List<SupplierDelivery> findByProcurement(Long projectId, Long procurementId) {
        findProcurement(projectId, procurementId);
        return deliveries.findByProcurementIdOrderByReceivedDateDescIdDesc(procurementId);
    }

    public SupplierDelivery find(Long projectId, Long procurementId, Long id) {
        findProcurement(projectId, procurementId);
        return deliveries.findByIdAndProcurementId(id, procurementId).orElseThrow(() -> new IllegalArgumentException("Приход не найден"));
    }

    public List<SupplierDelivery> history(Long invoiceId) {
        return deliveries.history(invoiceId);
    }

    public record Position(SupplierInvoiceLine line, BigDecimal received, BigDecimal remaining, BigDecimal maximum, BigDecimal previous) {
    }

    public List<Position> positions(Long invoiceId, Long scope, SupplierDelivery current) {
        Map<Long, BigDecimal> own = new LinkedHashMap<>();
        Set<Long> ids = new HashSet<>();
        if (current == null) {
            ids.add(invoiceId);
        } else {
            for (var entry : current.getLines()) {
                ids.add(entry.getSupplierInvoiceLine().getSupplierInvoice().getId());
                own.put(entry.getSupplierInvoiceLine().getId(), entry.getQuantity());
            }
        }
        Map<Long, BigDecimal> totals = new LinkedHashMap<>();
        deliveryLines.totals(ids).forEach(row -> totals.put((Long) row[0], (BigDecimal) row[1]));
        return invoiceLines.findForInvoices(ids).stream()
                .filter(line -> scope == null || scope.equals(line.getProcurementLine().getProcurement().getId()))
                .filter(line -> current == null || own.containsKey(line.getId()))
                .map(line -> {
                    BigDecimal previous = own.getOrDefault(line.getId(), BigDecimal.ZERO);
                    BigDecimal other = totals.getOrDefault(line.getId(), BigDecimal.ZERO).subtract(previous);
                    BigDecimal remaining = line.getQuantity().subtract(other);
                    var invoice = line.getSupplierInvoice();
                    BigDecimal maximum = invoice.getPaidDate() == null || invoice.getPaymentSubmittedDate() == null ? previous : remaining;
                    return new Position(line, other, remaining, maximum, previous);
                }).toList();
    }

    public SupplierDelivery prepare(Long invoiceId, Long scope) {
        SupplierDelivery result = new SupplierDelivery();
        result.setReceivedDate(LocalDate.now());
        for (var position : positions(invoiceId, scope, null)) {
            if (position.maximum().signum() > 0) {
                var line = new SupplierDeliveryLine();
                line.setSupplierInvoiceLine(position.line());
                line.setQuantity(BigDecimal.ZERO);
                result.getLines().add(line);
            }
        }
        return result;
    }

    public SupplierDelivery prepareForEdit(Long projectId, Long procurementId, Long id) {
        SupplierDelivery current = find(projectId, procurementId, id);
        SupplierDelivery input = new SupplierDelivery();
        input.setId(id);
        input.setRevision(current.getRevision());
        input.setReceivedDate(current.getReceivedDate());
        input.setNotes(current.getNotes());
        for (var entry : current.getLines()) {
            var line = new SupplierDeliveryLine();
            line.setSupplierInvoiceLine(entry.getSupplierInvoiceLine());
            line.setQuantity(entry.getQuantity());
            input.getLines().add(line);
        }
        return input;
    }

    public ProcurementLineProgress progress(ProcurementLine line) {
        BigDecimal ordered = ordered(line.getId());
        BigDecimal received = received(line.getId());
        return new ProcurementLineProgress(ordered, received, ordered.subtract(received).max(BigDecimal.ZERO));
    }

    @Transactional
    public List<SupplierDelivery> create(Long invoiceId, Long scope, SupplierDelivery input) {
        lockInvoice(invoiceId);
        var available = positions(invoiceId, scope, null);
        var groups = validate(input, available, null);
        groups.keySet().forEach(this::lockProcurement);
        checkRequested(groups, null);
        var actor = currentUser.require();
        Instant registered = Instant.now();
        List<SupplierDelivery> result = new java.util.ArrayList<>();
        for (var rows : groups.values()) {
            SupplierDelivery target = new SupplierDelivery();
            target.setProcurement(rows.getFirst().getProcurementLine().getProcurement());
            target.registerAt(registered);
            target.setCreatedById(actor.id());
            target.setCreatedByName(actor.fullName());
            rows.forEach(row -> row.setDelivery(target));
            target.getLines().addAll(rows);
            setHeader(target, input);
            result.add(deliveries.save(target));
        }
        return result;
    }

    private void setHeader(SupplierDelivery target, SupplierDelivery input) {
        target.setReceivedDate(input.getReceivedDate());
        target.setNotes(trim(input.getNotes()));
    }

    private void lockInvoice(Long id) {
        if (jdbc.queryForList("select id from supplier_invoices where id=? for update", id).isEmpty()) {
            throw new IllegalArgumentException("Счёт не найден");
        }
    }

    private void lockProcurement(Long id) {
        if (jdbc.queryForList("select id from procurements where id=? and deleted_at is null for update", id).isEmpty()) {
            throw new IllegalArgumentException("Закупка недоступна");
        }
    }

    private SupplierDelivery locked(Long projectId, Long procurementId, Long id, Long revision) {
        jdbc.queryForList("""
                select distinct l.supplier_invoice_id from supplier_delivery_lines d
                join supplier_invoice_lines l on l.id=d.supplier_invoice_line_id
                where d.supplier_delivery_id=? order by l.supplier_invoice_id
                """, Long.class, id).forEach(this::lockInvoice);
        lockProcurement(procurementId);
        if (revision == null || jdbc.queryForList("""
                select id from supplier_deliveries where id=? and revision=? and procurement_id=? for update
                """, id, revision, procurementId).isEmpty()) {
            throw new IllegalStateException("Приход изменён или удалён. Обновите страницу");
        }
        return find(projectId, procurementId, id);
    }

    @Transactional
    public SupplierDelivery update(Long projectId, Long procurementId, Long id, SupplierDelivery input) {
        var target = locked(projectId, procurementId, id, input.getRevision());
        var groups = validate(input, positions(null, procurementId, target), target);
        Map<Long, BigDecimal> replacement = new LinkedHashMap<>();
        groups.get(procurementId).forEach(row -> replacement.put(row.getSupplierInvoiceLine().getId(), row.getQuantity()));
        checkRequested(groups, id);
        checkProduction(target, replacement);
        target.getLines().removeIf(row -> !replacement.containsKey(row.getSupplierInvoiceLine().getId()));
        target.getLines().forEach(row -> row.setQuantity(replacement.get(row.getSupplierInvoiceLine().getId())));
        var actor = currentUser.require();
        target.setEditedById(actor.id());
        target.setEditedByName(actor.fullName());
        target.setEditedAt(Instant.now());
        setHeader(target, input);
        deliveries.flush();
        return target;
    }

    @Transactional
    public void delete(Long projectId, Long procurementId, Long id, Long revision) {
        var target = locked(projectId, procurementId, id, revision);
        checkProduction(target, Map.of());
        var actor = currentUser.require();
        jdbc.update("""
                insert into receipt_deletions(delivery_id,line_id,deleted_at,deleted_by_id,deleted_by_name,
                    created_by_id,created_by_name,received_date,procurement_id,invoice_id,invoice_line_id,quantity,measurement_unit_id)
                select d.id,r.id,current_timestamp,?,?,d.created_by_id,d.created_by_name,d.received_date,
                    d.procurement_id,l.supplier_invoice_id,l.id,r.quantity,c.measurement_unit_id
                from supplier_deliveries d join supplier_delivery_lines r on r.supplier_delivery_id=d.id
                join supplier_invoice_lines l on l.id=r.supplier_invoice_line_id
                join procurement_lines p on p.id=l.procurement_line_id join project_items i on i.id=p.project_item_id
                join catalog_items c on c.id=i.catalog_item_id where d.id=?
                """, actor.id(), actor.fullName(), id);
        deliveries.delete(target);
        deliveries.flush();
    }

    private void checkProduction(SupplierDelivery target, Map<Long, BigDecimal> replacement) {
        Map<Long, BigDecimal> reductions = new TreeMap<>();
        for (var row : target.getLines()) {
            BigDecimal next = replacement.getOrDefault(row.getSupplierInvoiceLine().getId(), BigDecimal.ZERO);
            reductions.merge(row.getProcurementLine().getProjectItem().getId(), row.getQuantity().subtract(next), BigDecimal::add);
        }
        reductions.values().removeIf(value -> value.signum() <= 0);
        production.check(target.getProcurement().getContractLineId(), reductions);
    }

    private void checkRequested(Map<Long, List<SupplierDeliveryLine>> groups, Long excluded) {
        Map<Long, BigDecimal> limits = new LinkedHashMap<>();
        for (var rows : groups.values()) {
            for (var row : rows) {
                var line = row.getProcurementLine();
                limits.putIfAbsent(line.getId(), line.getRequestedQuantity());
                limits.compute(line.getId(), (id, value) -> value.subtract(row.getQuantity()));
            }
        }
        deliveryLines.receivedTotals(limits.keySet(), excluded)
                .forEach(row -> limits.compute((Long) row[0], (id, value) -> value.subtract((BigDecimal) row[1])));
        if (limits.values().stream().anyMatch(value -> value.signum() < 0)) {
            throw new IllegalArgumentException("Превышено количество в закупке");
        }
    }

    private Map<Long, List<SupplierDeliveryLine>> validate(SupplierDelivery input, List<Position> available, SupplierDelivery current) {
        LocalDate date = input.getReceivedDate();
        if (date == null) {
            throw new IllegalArgumentException("Укажите дату прихода");
        }
        Map<Long, Position> byId = new LinkedHashMap<>();
        available.forEach(p -> byId.put(p.line().getId(), p));
        Map<Long, List<SupplierDeliveryLine>> groups = new TreeMap<>();
        Set<Long> selected = new HashSet<>();
        for (var value : input.getLines()) {
            var ref = value == null ? null : value.getSupplierInvoiceLine();
            Position position = ref == null ? null : byId.get(ref.getId());
            if (position == null || !selected.add(ref.getId())) {
                throw new IllegalArgumentException("Проверьте принадлежность и уникальность строк счёта");
            }
            BigDecimal quantity = value.getQuantity();
            if (quantity == null || quantity.signum() == 0) {
                continue;
            }
            var line = position.line();
            var source = line.getProcurementLine();
            var invoice = line.getSupplierInvoice();
            if (!MeasurementUnit.matchesStep(quantity, source.getProjectItem().getCatalogItem().getQuantityStep())) {
                throw new IllegalArgumentException("Количество должно быть положительным и соответствовать шагу единицы измерения");
            }
            boolean increase = quantity.compareTo(position.previous()) > 0;
            if (increase && (invoice.getPaymentSubmittedDate() == null || invoice.getPaidDate() == null)) {
                throw new IllegalArgumentException("Для регистрации прихода требуется оплата счёта");
            }
            if ((current == null || increase || !date.equals(current.getReceivedDate())) && (date.isAfter(LocalDate.now())
                    || invoice.getPaidDate() != null && date.isBefore(invoice.getPaidDate()))) {
                throw new IllegalArgumentException("Проверьте дату прихода. Допустим период от даты оплаты до сегодняшнего дня");
            }
            if (quantity.compareTo(position.maximum()) > 0) {
                throw new IllegalArgumentException("Остаток изменился или превышен. Обновите данные и проверьте количество");
            }
            SupplierDeliveryLine row = new SupplierDeliveryLine();
            row.setSupplierInvoiceLine(line);
            row.setProcurementLine(source);
            row.setQuantity(quantity.setScale(4));
            groups.computeIfAbsent(source.getProcurement().getId(), key -> new java.util.ArrayList<>()).add(row);
        }
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("Укажите полученное количество хотя бы по одной позиции");
        }
        return groups;
    }

    private Procurement findProcurement(Long projectId, Long procurementId) {
        return procurements.findActiveByIdAndProjectId(procurementId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Закупка не найдена"));
    }

    private BigDecimal ordered(Long procurementLineId) {
        return invoiceLines.orderedByProcurementLine(procurementLineId);
    }

    private BigDecimal received(Long procurementLineId) {
        return deliveryLines.receivedByProcurementLine(procurementLineId);
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
