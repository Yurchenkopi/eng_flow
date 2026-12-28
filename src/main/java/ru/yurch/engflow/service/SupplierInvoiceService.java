package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import ru.yurch.engflow.model.DeliveryTermType;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.MaterialTransferInvoiceAllocationRepository;
import ru.yurch.engflow.repository.ProcurementLineRepository;
import ru.yurch.engflow.repository.SupplierDeliveryLineRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;

@Service
@Transactional(readOnly = true)
public class SupplierInvoiceService {

    private final ru.yurch.engflow.security.CurrentUserService currentUser;
    private final ru.yurch.engflow.security.AccessService access;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private static final Logger LOGGER = LoggerFactory.getLogger(SupplierInvoiceService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "png", "jpg", "jpeg", "webp", "xls", "xlsx");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final SupplierInvoiceRepository invoices;
    private final SupplierInvoiceLineRepository lines;
    private final ProcurementLineRepository procurementLines;
    private final ProcurementService procurements;
    private final SupplierDeliveryLineRepository deliveryLines;
    private final MaterialTransferInvoiceAllocationRepository materialTransferAllocations;
    private final FileStorageService files;

    public SupplierInvoiceService(
            ru.yurch.engflow.security.AccessService access,
            ru.yurch.engflow.security.CurrentUserService currentUser,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            SupplierInvoiceRepository invoices,
            SupplierInvoiceLineRepository lines,
            ProcurementLineRepository procurementLines,
            ProcurementService procurements,
            SupplierDeliveryLineRepository deliveryLines,
            MaterialTransferInvoiceAllocationRepository materialTransferAllocations,
            FileStorageService files) {
        this.access = access;
        this.currentUser = currentUser;
        this.jdbc = jdbc;
        this.invoices = invoices;
        this.lines = lines;
        this.procurementLines = procurementLines;
        this.procurements = procurements;
        this.deliveryLines = deliveryLines;
        this.materialTransferAllocations = materialTransferAllocations;
        this.files = files;
    }

    public SupplierInvoice find(Long id) {
        return invoices.findWithSupplierById(id).orElseThrow(() -> new IllegalArgumentException("Счет не найден"));
    }

    public SupplierInvoice find(Long projectId, Long procurementId, Long id) {
        Procurement procurement = procurements.find(projectId, procurementId);
        SupplierInvoice invoice = find(id);
        if (!invoice.getSupplier().getId().equals(procurement.getSupplier().getId())) {
            throw new IllegalArgumentException("Счет относится к другому поставщику");
        }
        return invoice;
    }

    public List<SupplierInvoice> search(String query, Long supplierId, Long projectId, String sort, String direction) {
        String property = switch (sort == null ? "" : sort) {
            case "number" -> "invoiceNumber";
            case "supplier" -> "supplier.name";
            default -> "invoiceDate";
        };
        Sort.Direction sortDirection = "asc".equalsIgnoreCase(direction) ? Sort.Direction.ASC : Sort.Direction.DESC;
        Sort ordering = Sort.by(sortDirection, property);
        if (!"id".equals(property)) {
            ordering = ordering.and(Sort.by(Sort.Direction.DESC, "id"));
        }
        return invoices.search(trim(query) == null ? "" : trim(query), supplierId, projectId, ordering);
    }

    public List<SupplierInvoice> candidatesForProcurement(Long projectId, Long procurementId) {
        Procurement procurement = procurements.find(projectId, procurementId);
        Set<Long> linked = invoices.findByProcurementId(procurementId).stream()
                .map(SupplierInvoice::getId)
                .collect(java.util.stream.Collectors.toSet());
        return invoices.findBySupplierIdOrderByInvoiceDateDescIdDesc(procurement.getSupplier().getId()).stream()
                .filter(invoice -> invoice.getPaidDate() == null && !linked.contains(invoice.getId()))
                .toList();
    }

    public List<SupplierInvoiceLine> lines(Long invoiceId) {
        return lines.findBySupplierInvoiceIdOrderByIdAsc(invoiceId);
    }

    public List<SupplierInvoiceLine> lines(Long invoiceId, Long procurementId) {
        return lines.findByInvoiceAndProcurement(invoiceId, procurementId);
    }

    public List<ProcurementLine> availableProcurementLines(Long projectId, Long procurementId, Long invoiceId) {
        find(projectId, procurementId, invoiceId);
        Set<Long> added = lines(invoiceId).stream()
                .map(line -> line.getProcurementLine().getId())
                .collect(java.util.stream.Collectors.toSet());
        return procurementLines.findByProcurementIdOrderByIdAsc(procurementId).stream()
                .filter(line -> !added.contains(line.getId()))
                .filter(line -> remainingToInvoice(line).signum() > 0)
                .toList();
    }

    public Map<Long, BigDecimal> remainingToInvoice(Collection<ProcurementLine> procurementLines) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        procurementLines.forEach(line -> result.put(line.getId(), remainingToInvoice(line)));
        return result;
    }

    private BigDecimal remainingToInvoice(ProcurementLine line) {
        return line.getRequestedQuantity()
                .subtract(lines.allocatedByProcurementLine(line.getId()))
                .max(BigDecimal.ZERO);
    }

    @Transactional
    public SupplierInvoice create(Long projectId, Long procurementId, SupplierInvoice value, MultipartFile file) {
        Procurement procurement = procurements.find(projectId, procurementId);
        value.setId(null);
        if (value.getPaidDate() != null) {
            throw new IllegalArgumentException("Оплата подтверждается отдельно");
        }
        value.setCreatedById(currentUser.require().id());
        value.setPaymentSubmittedById(null);
        value.setPaymentSubmittedByName(null);
        value.setPaymentSubmittedAt(null);
        if (value.getPaymentSubmittedDate() != null) {
            submissionAuthor(value);
        }
        value.setSupplier(procurement.getSupplier());
        normalize(value);
        StoredFile stored = storeInvoiceFile(value, file);
        applyStoredFile(value, stored);
        try {
            return invoices.save(value);
        } catch (RuntimeException exception) {
            deleteQuietly(stored == null ? null : stored.storageKey());
            throw exception;
        }
    }

    @Transactional
    public SupplierInvoice update(Long projectId, Long procurementId, Long id, SupplierInvoice value, MultipartFile file) {
        lockInvoice(id);
        find(projectId, procurementId, id);
        return update(id, value, file);
    }

    @Transactional
    public SupplierInvoice update(Long id, SupplierInvoice value, MultipartFile file) {
        lockInvoice(id);
        SupplierInvoice current = find(id);
        current.setInvoiceNumber(value.getInvoiceNumber());
        current.setInvoiceDate(value.getInvoiceDate());
        String currency = CurrencySupport.normalize(value.getCurrencyCode());
        if (!currency.equals(current.getCurrencyCode()) || value.exchangeRateSpecified()) {
            current.setExchangeRate(value.getExchangeRate());
            current.setExchangeRateDate(value.getExchangeRateDate());
        }
        current.setCurrencyCode(currency);
        current.setNotes(trim(value.getNotes()));
        normalize(current);
        String previousStorageKey = current.getFileStorageName();
        StoredFile stored = storeInvoiceFile(current, file, previousStorageKey);
        applyStoredFile(current, stored);
        SupplierInvoice saved;
        try {
            saved = invoices.save(current);
        } catch (RuntimeException exception) {
            if (stored != null && !stored.storageKey().equals(previousStorageKey)) {
                deleteQuietly(stored.storageKey());
            }
            throw exception;
        }
        if (stored != null && !stored.storageKey().equals(previousStorageKey)) {
            deleteAfterCommit(previousStorageKey);
        }
        recalculateDeliveryDates(saved);
        return saved;
    }

    @Transactional
    public void submitForPayment(Long projectId, Long procurementId, Long id) {
        lockInvoice(id);
        find(projectId, procurementId, id);
        submitForPayment(id);
    }

    @Transactional
    public void submitForPayment(Long id) {
        lockInvoice(id);
        SupplierInvoice invoice = find(id);
        submitIfNeeded(invoice);
    }

    private void submitIfNeeded(SupplierInvoice invoice) {
        if (invoice.getPaymentSubmittedDate() == null) {
            submissionAuthor(invoice);
            invoice.setPaymentSubmittedDate(LocalDate.now());
            recalculateDeliveryDates(invoice);
        }
    }

    public record PaymentControl(long revision, java.time.OffsetDateTime cancelledAt, String cancelledBy, String lockedReason) {
    }

    public PaymentControl paymentControl(Long id) {
        String reason = InvoiceMailStore.isSending(jdbc, id)
                ? "Отправка счёта выполняется"
                : !deliveryLines.totals(Set.of(id)).isEmpty() ? "По счёту зарегистрирован приход" : null;
        return jdbc.query("""
                select id,cancelled_at,cancelled_by_name from invoice_payment_cancellations
                where invoice_id=? order by id desc limit 1
                """, (rs, row) -> new PaymentControl(rs.getLong(1), rs.getObject(2, java.time.OffsetDateTime.class),
                rs.getString(3), reason), id).stream().findFirst().orElse(new PaymentControl(0, null, null, reason));
    }

    @Transactional
    public void setPaymentSubmission(Long id, boolean submitted, long expectedRevision) {
        lockInvoice(id);
        var invoice = find(id);
        long revision = jdbc.queryForObject("select coalesce(max(id),0) from invoice_payment_cancellations where invoice_id=?",
                Long.class, id);
        if (revision != expectedRevision) {
            throw new IllegalStateException("Статус счёта изменился. Обновите карточку.");
        }
        if (submitted) {
            submitIfNeeded(invoice);
            return;
        }
        if (invoice.getPaymentSubmittedDate() == null) {
            return;
        }
        ensureOrderedQuantityIsNotReducedBelowReceived(invoice, null);
        var actor = currentUser.require();
        var submittedAt = invoice.getPaymentSubmittedAt() == null
                ? null
                : invoice.getPaymentSubmittedAt().atOffset(java.time.ZoneOffset.UTC);
        jdbc.update("""
                insert into invoice_payment_cancellations(invoice_id,submitted_date,submitted_at,submitted_by_id,
                submitted_by_name,cancelled_at,cancelled_by_id,cancelled_by_name)
                values(?,?,?,?,?,current_timestamp,?,?)
                """, id, invoice.getPaymentSubmittedDate(), submittedAt, invoice.getPaymentSubmittedById(),
                invoice.getPaymentSubmittedByName(), actor.id(), actor.fullName());
        invoice.setPaymentSubmittedDate(null);
        invoice.setPaymentSubmittedAt(null);
        invoice.setPaymentSubmittedById(null);
        invoice.setPaymentSubmittedByName(null);
        recalculateDeliveryDates(invoice);
    }

    @Transactional
    public void unlink(Long projectId, Long procurementId, Long invoiceId) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        SupplierInvoice invoice = find(projectId, procurementId, invoiceId);
        List<SupplierInvoiceLine> procurementInvoiceLines = lines(invoiceId, procurementId);
        for (SupplierInvoiceLine line : procurementInvoiceLines) {
            ensureLineQuantityNotBelowReceived(line, invoice, BigDecimal.ZERO);
            ensureLineIsNotUsedInMaterialTransfer(line);
        }
        lines.deleteByInvoiceAndProcurement(invoiceId, procurementId);
    }

    @Transactional
    public void delete(Long id) {
        lockInvoice(id);
        SupplierInvoice invoice = find(id);
        ensureOrderedQuantityIsNotReducedBelowReceived(invoice, null);
        lines(id).forEach(this::ensureLineIsNotUsedInMaterialTransfer);
        String storageKey = invoice.getFileStorageName();
        lines.deleteBySupplierInvoiceId(id);
        invoices.delete(invoice);
        deleteAfterCommit(storageKey);
    }

    private Map<Long, BigDecimal> allocatedForProcurement(Long procurementId) {
        Map<Long, BigDecimal> amounts = new LinkedHashMap<>();
        lines.allocatedForProcurement(procurementId).forEach(row -> amounts.put((Long) row[0], (BigDecimal) row[1]));
        return amounts;
    }

    private static BigDecimal allowance(ProcurementLine source, BigDecimal current, Map<Long, BigDecimal> allocated) {
        return source.getRequestedQuantity().subtract(allocated.getOrDefault(source.getId(), BigDecimal.ZERO)).add(current);
    }

    public Map<Long, BigDecimal> maxInvoiceQuantities(Long procurementId, List<SupplierInvoiceLine> visible) {
        var allocated = allocatedForProcurement(procurementId);
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        visible.forEach(line -> result.put(line.getId(), allowance(line.getProcurementLine(), line.getQuantity(), allocated)));
        return result;
    }

    /**
     * The header serializes edits to this invoice; the order lock also serializes
     * allocation across different invoices.
     */
    @Transactional
    public void saveLines(Long projectId, Long procurementId, Long invoiceId, InvoiceLineBatch.Form form) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        if (!access.project(projectId)) {
            throw new org.springframework.security.access.AccessDeniedException("Нет права изменять позиции этой закупки");
        }
        var invoice = find(projectId, procurementId, invoiceId);
        var visible = lines(invoiceId, procurementId);
        if (form == null || form.rows() == null) {
            throw new IllegalArgumentException("Отсутствуют строки счёта");
        }
        if (!InvoiceLineBatch.revision(invoice, procurementId, visible).equals(form.revision())) {
            throw new IllegalStateException("Данные счёта изменились. Сверьте введённые значения и обновите страницу.");
        }
        Map<Long, SupplierInvoiceLine> existing = new LinkedHashMap<>();
        visible.forEach(line -> existing.put(line.getId(), line));
        Map<Long, ProcurementLine> sources = new LinkedHashMap<>();
        procurementLines.findByProcurementIdOrderByIdAsc(procurementId).forEach(line -> sources.put(line.getId(), line));
        var allocated = allocatedForProcurement(procurementId);
        var errors = new ArrayList<InvoiceLineBatch.Problem>();
        var changes = new ArrayList<LineChange>();
        Set<Long> usedSources = new LinkedHashSet<>();
        Set<Long> usedIds = new LinkedHashSet<>();
        for (int i = 0; i < form.rows().size(); i++) {
            var row = form.rows().get(i);
            if (row == null || !sources.containsKey(row.procurementLineId())) {
                errors.add(new InvoiceLineBatch.Problem(i, "procurementLineId", "Выберите позицию текущей закупки"));
                continue;
            }
            if (!usedSources.add(row.procurementLineId())) {
                errors.add(new InvoiceLineBatch.Problem(i, "procurementLineId", "Позиция уже выбрана в этом счёте"));
                continue;
            }
            var old = existing.get(row.id());
            if (row.id() != null && (old == null || !old.getProcurementLine().getId().equals(row.procurementLineId())
                    || !usedIds.add(row.id()))) {
                errors.add(new InvoiceLineBatch.Problem(i, "id", "Строка не относится к этой позиции счёта и закупки"));
                continue;
            }
            if (Boolean.TRUE.equals(row.deleted())) {
                if (old == null) {
                    errors.add(new InvoiceLineBatch.Problem(i, "deleted", "Можно удалить только сохранённую строку"));
                } else {
                    try {
                        ensureLineQuantityNotBelowReceived(old, invoice, BigDecimal.ZERO);
                        ensureLineIsNotUsedInMaterialTransfer(old);
                        changes.add(new LineChange(old, null));
                    } catch (IllegalStateException ex) {
                        errors.add(new InvoiceLineBatch.Problem(i, "deleted", ex.getMessage()));
                    }
                }
            } else {
                var value = InvoiceLineBatch.values(row, i, errors);
                var source = sources.get(row.procurementLineId());
                value.setProcurementLine(source);
                value.setSupplierInvoice(invoice);
                validateBatchQuantity(i, source, value, old, allocated, errors);
                if (old == null && invoice.getPaymentSubmittedDate() != null && !active(source.getProcurement())) {
                    errors.add(new InvoiceLineBatch.Problem(i, "procurementLineId",
                            "В переданный на оплату счёт нельзя добавить предварительную закупку"));
                }
                normalizeBatchTerm(i, value, invoice, errors);
                changes.add(new LineChange(old, value));
            }
        }
        if (!usedIds.equals(existing.keySet())) {
            errors.add(new InvoiceLineBatch.Problem(-1, "rows",
                    "Не все существующие строки учтены. Для удаления используйте действие в строке."));
        }
        if (!errors.isEmpty()) {
            throw new InvoiceLineBatch.Invalid(errors);
        }
        for (var change : changes) {
            if (change.value() == null) {
                lines.delete(change.old());
            } else {
                if (change.old() == null) {
                    lines.save(change.value());
                } else {
                    copyLineValues(change.old(), change.value());
                }
            }
        }
    }

    private record LineChange(SupplierInvoiceLine old, SupplierInvoiceLine value) {
    }

    private void validateBatchQuantity(
            int index,
            ProcurementLine source,
            SupplierInvoiceLine value,
            SupplierInvoiceLine old,
            Map<Long, BigDecimal> allocated,
            List<InvoiceLineBatch.Problem> errors) {
        if (value.getQuantity() == null) {
            return;
        }
        try {
            validateQuantity(value.getQuantity(), source);
            var max = allowance(source, old == null ? BigDecimal.ZERO : old.getQuantity(), allocated);
            if (value.getQuantity().compareTo(max) > 0) {
                throw new IllegalArgumentException("Доступно по закупке: " + max.max(BigDecimal.ZERO).stripTrailingZeros().toPlainString());
            }
            if (old != null) {
                ensureLineQuantityNotBelowReceived(old, value.getSupplierInvoice(), value.getQuantity());
                ensureLineQuantityNotBelowMaterialTransfer(old, value.getQuantity());
            }
        } catch (IllegalArgumentException | IllegalStateException ex) {
            errors.add(new InvoiceLineBatch.Problem(index, "quantity", ex.getMessage()));
        }
    }

    private void normalizeBatchTerm(int index, SupplierInvoiceLine value, SupplierInvoice invoice, List<InvoiceLineBatch.Problem> errors) {
        var type = value.getDeliveryTermType();
        if (type == null || type == DeliveryTermType.FIXED_DATE && value.getPlannedDeliveryDate() == null
                || type != DeliveryTermType.FIXED_DATE && value.getDeliveryTermDays() == null) {
            return;
        }
        LocalDate base = invoice.deliveryBaseDate();
        // Validate relative terms even before the invoice is submitted. The date itself
        // must stay unset until submission.
        LocalDate checkBase = base == null ? invoice.getInvoiceDate() : base;
        if (type != DeliveryTermType.FIXED_DATE && calculateDate(checkBase, type, value.getDeliveryTermDays()).getYear() > 9999) {
            errors.add(new InvoiceLineBatch.Problem(index, "deliveryTermDays", "Расчётная дата выходит за пределы допустимого года"));
            return;
        }
        normalizeLine(value, base);
    }

    private void copyLineValues(SupplierInvoiceLine target, SupplierInvoiceLine source) {
        target.setQuantity(source.getQuantity());
        target.setUnitPrice(source.getUnitPrice());
        target.setNotes(trim(source.getNotes()));
        target.setDeliveryTermType(source.getDeliveryTermType());
        target.setDeliveryTermDays(source.getDeliveryTermDays());
        target.setPlannedDeliveryDate(source.getPlannedDeliveryDate());
    }

    @Transactional
    public SupplierInvoiceLine addLine(Long projectId, Long procurementId, Long invoiceId, SupplierInvoiceLine value) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        SupplierInvoice invoice = find(projectId, procurementId, invoiceId);
        if (value.getProcurementLine() == null || value.getProcurementLine().getId() == null) {
            throw new IllegalArgumentException("Выберите позицию закупки");
        }
        ProcurementLine procurementLine = procurementLines.findByIdAndProcurementId(value.getProcurementLine().getId(), procurementId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция закупки не принадлежит этой закупке"));
        if (!procurementLine.getProcurement().getSupplier().getId().equals(invoice.getSupplier().getId())) {
            throw new IllegalArgumentException("Поставщик позиции закупки не совпадает с поставщиком счета");
        }
        validateQuantity(value.getQuantity(), procurementLine);
        if (lines.existsBySupplierInvoiceIdAndProcurementLineId(invoiceId, procurementLine.getId())) {
            throw new IllegalArgumentException("Позиция уже добавлена в этот счет");
        }
        BigDecimal total = lines.allocatedByProcurementLine(procurementLine.getId()).add(value.getQuantity());
        if (total.compareTo(procurementLine.getRequestedQuantity()) > 0) {
            throw new IllegalArgumentException("Суммарное количество по счетам превышает запрошенное");
        }
        value.setId(null);
        value.setSupplierInvoice(invoice);
        value.setProcurementLine(procurementLine);
        value.setNotes(trim(value.getNotes()));
        if (invoice.getPaymentSubmittedDate() != null && !active(procurementLine.getProcurement())) {
            throw new IllegalArgumentException("В переданный на оплату счёт нельзя добавить предварительную закупку");
        }
        normalizeLine(value, invoice.getPaymentSubmittedDate());
        return lines.save(value);
    }

    @Transactional
    public SupplierInvoiceLine updateLineQuantity(
            Long projectId,
            Long procurementId,
            Long invoiceId,
            Long lineId,
            BigDecimal quantity) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        SupplierInvoiceLine value = new SupplierInvoiceLine();
        value.setQuantity(quantity);
        SupplierInvoiceLine current = requireContextLine(projectId, procurementId, invoiceId, lineId);
        value.setUnitPrice(current.getUnitPrice());
        value.setNotes(current.getNotes());
        value.setDeliveryTermType(current.getDeliveryTermType());
        value.setDeliveryTermDays(current.getDeliveryTermDays());
        value.setPlannedDeliveryDate(current.getPlannedDeliveryDate());
        return updateLine(projectId, procurementId, invoiceId, lineId, value);
    }

    @Transactional
    public SupplierInvoiceLine updateLine(
            Long projectId,
            Long procurementId,
            Long invoiceId,
            Long lineId,
            SupplierInvoiceLine value) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        SupplierInvoice invoice = find(projectId, procurementId, invoiceId);
        SupplierInvoiceLine line = requireContextLine(projectId, procurementId, invoiceId, lineId);
        validateQuantity(value.getQuantity(), line.getProcurementLine());
        BigDecimal otherAllocated = lines.allocatedByProcurementLine(line.getProcurementLine().getId()).subtract(line.getQuantity());
        if (otherAllocated.add(value.getQuantity()).compareTo(line.getProcurementLine().getRequestedQuantity()) > 0) {
            throw new IllegalArgumentException("Суммарное количество по счетам превышает запрошенное");
        }
        ensureLineQuantityNotBelowReceived(line, invoice, value.getQuantity());
        ensureLineQuantityNotBelowMaterialTransfer(line, value.getQuantity());
        copyLineValues(line, value);
        normalizeLine(line, invoice.deliveryBaseDate());
        return lines.save(line);
    }

    @Transactional
    public void deleteLine(Long projectId, Long procurementId, Long invoiceId, Long lineId) {
        lockHeader(invoiceId);
        lockProcurement(procurementId);
        SupplierInvoice invoice = find(projectId, procurementId, invoiceId);
        SupplierInvoiceLine line = requireContextLine(projectId, procurementId, invoiceId, lineId);
        ensureLineQuantityNotBelowReceived(line, invoice, BigDecimal.ZERO);
        ensureLineIsNotUsedInMaterialTransfer(line);
        lines.delete(line);
    }

    @Transactional
    public void confirmPayment(Long id, LocalDate date) {
        lockHeader(id);
        var invoice = find(id);
        var actor = currentUser.require();
        invoice.confirmPayment(date, actor.id(), actor.fullName());
        recalculateDeliveryDates(invoice);
    }

    private void submissionAuthor(SupplierInvoice invoice) {
        validateSubmission(invoice);
        var actor = currentUser.require();
        recordSubmission(invoice, actor.id(), actor.fullName(), java.time.Instant.now());
    }

    void validateSubmission(SupplierInvoice invoice) {
        if (invoice.getId() == null) {
            throw new IllegalArgumentException("Сначала добавьте позиции счёта");
        }
        lines.flush();
        var rows = lines(invoice.getId());
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Сначала добавьте позиции счёта");
        }
        var errors = new java.util.ArrayList<String>();
        for (var row : rows) {
            var pl = row.getProcurementLine();
            var order = pl.getProcurement();
            if (!active(order)) {
                errors.add("Закупка № " + order.getSequenceNumber() + " · " + order.getProject().getDesignation() + " · "
                        + pl.getProjectItem().getCatalogItem().getDesignation() + " — нет действующего договора");
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join(", ", errors));
        }
    }

    private void recordSubmission(SupplierInvoice invoice, long authorId, String authorName, java.time.Instant submittedAt) {
        invoice.setPaymentSubmittedById(authorId);
        invoice.setPaymentSubmittedByName(authorName);
        invoice.setPaymentSubmittedAt(submittedAt);
    }

    // Called after the committed SMTP claim has been accepted. The batch
    // transaction holds the invoice lock.
    void submittedByMail(long id, long authorId, String authorName, java.time.OffsetDateTime acceptedAt) {
        var invoice = find(id);
        if (invoice.getPaymentSubmittedDate() == null && invoice.getPaidDate() == null) {
            recordSubmission(invoice, authorId, authorName, acceptedAt.toInstant());
            invoice.setPaymentSubmittedDate(acceptedAt.toLocalDate());
            recalculateDeliveryDates(invoice);
        }
    }

    private boolean active(ru.yurch.engflow.model.Procurement order) {
        return order.getContractLine() != null && order.getContractLine().getStatus() == ru.yurch.engflow.model.ContractStatus.ACTIVE;
    }

    private void lockProcurement(Long id) {
        jdbc.queryForList("select id from procurements where id=? order by id for update", id);
    }

    private void lockHeader(Long id) {
        if (jdbc.queryForList("select id from supplier_invoices where id=? and paid_date is null for update", id).isEmpty()) {
            throw new IllegalStateException("Счёт уже оплачен или недоступен. Изменения запрещены");
        }
        InvoiceMailStore.requireNotSending(jdbc, id);
    }

    private void lockInvoice(Long id) {
        lockHeader(id);
        if (!access.invoice(id)) {
            throw new org.springframework.security.access.AccessDeniedException("Требуются права на все проекты счёта");
        }
        jdbc.queryForList("select p.id from procurements p where exists (select 1 from procurement_lines pl"
                + " join supplier_invoice_lines il on il.procurement_line_id=pl.id where pl.procurement_id=p.id"
                + " and il.supplier_invoice_id=?) order by p.id for update", id);
    }

    private void ensureLineIsNotUsedInMaterialTransfer(SupplierInvoiceLine line) {
        if (materialTransferAllocations.existsBySupplierInvoiceLineId(line.getId())) {
            throw new IllegalStateException(
                    "Позицию счета нельзя удалить: она используется в накладной. "
                            + "Сначала измените распределение по счетам в накладной");
        }
    }

    private void ensureLineQuantityNotBelowMaterialTransfer(SupplierInvoiceLine line, BigDecimal quantity) {
        BigDecimal used = materialTransferAllocations.allocatedBySupplierInvoiceLineId(line.getId());
        if (quantity.compareTo(used) < 0) {
            throw new IllegalArgumentException("Количество по счету нельзя уменьшить ниже уже указанного в накладных: "
                    + used.stripTrailingZeros().toPlainString());
        }
    }

    public List<Object[]> outstandingDates(Long projectId, Collection<Long> ids) {
        return lines.outstandingDates(projectId, ids);
    }

    public List<SupplierInvoiceLine> linesForProjectItems(Long projectId, Collection<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        return lines.findForProjectItems(projectId, itemIds);
    }

    public InvoiceAmountSummary invoiceSummary(Long invoiceId) {
        SupplierInvoice invoice = find(invoiceId);
        return invoiceSummary(invoice.getCurrencyCode(), lines(invoiceId));
    }

    public Map<Long, InvoiceAmountSummary> scopedSummaries(List<SupplierInvoice> documents, Long project, Long contract) {
        return scopedSummaries(documents, project, contract, null);
    }

    public Map<Long, InvoiceAmountSummary> scopedSummaries(
            List<SupplierInvoice> documents,
            Long project,
            Long contract,
            Set<Long> selectedLines) {
        if (documents.isEmpty()) {
            return Map.of();
        }
        var ids = documents.stream().map(SupplierInvoice::getId).collect(java.util.stream.Collectors.toSet());
        var selected = lines.findForInvoices(ids).stream().filter(row -> {
            var order = row.getProcurementLine().getProcurement();
            return (project == null || project.equals(order.getProject().getId())) &&
                    (contract == null || order.getContractLine() != null && contract.equals(order.getContractLine().getContract().getId()))
                    && (selectedLines == null || selectedLines.contains(order.getContractLineId()));
        }).toList();
        var result = new LinkedHashMap<Long, InvoiceAmountSummary>();
        groupByInvoice(selected)
                .forEach((id, rows) -> result.put(id, invoiceSummary(rows.getFirst().getSupplierInvoice().getCurrencyCode(), rows)));
        return result;
    }

    public Map<Long, InvoiceAmountSummary> invoiceSummaries(List<SupplierInvoice> procurementInvoices) {
        if (procurementInvoices.isEmpty()) {
            return Map.of();
        }
        Set<Long> ids = procurementInvoices.stream().map(SupplierInvoice::getId).collect(java.util.stream.Collectors.toSet());
        Map<Long, List<SupplierInvoiceLine>> grouped = groupByInvoice(lines.findForInvoices(ids));
        Map<Long, InvoiceAmountSummary> result = new LinkedHashMap<>();
        procurementInvoices.forEach(invoice -> result.put(invoice.getId(),
                invoiceSummary(invoice.getCurrencyCode(), grouped.getOrDefault(invoice.getId(), List.of()))));
        return result;
    }

    public ProcurementFinancialSummary financialSummary(Long procurementId) {
        return summarizeCosts(lines.findByProcurementId(procurementId));
    }

    public ProcurementFinancialSummary contractCosts(Collection<Long> lineIds) {
        return contractCosts(lineIds, Set.of());
    }

    public ProcurementFinancialSummary contractCosts(Collection<Long> lineIds, Set<String> selected) {
        var billed = lineIds.isEmpty() ? List.<SupplierInvoiceLine>of() : lines.findForContractLines(lineIds);
        return summarizeCosts(selected.isEmpty() ? billed : billed.stream().filter(line -> {
            var procurementLine = line.getProcurementLine();
            String key = procurementLine.getProcurement().getContractLineId() + ":" + procurementLine.getProjectItem().getId();
            return selected.contains(key);
        }).toList());
    }

    private ProcurementFinancialSummary summarizeCosts(List<SupplierInvoiceLine> billed) {
        var money = ProjectCostCalculationService.moneyForLines(billed);
        return new ProcurementFinancialSummary(money.totals(), money.missingPrices());
    }

    public Map<Long, List<Project>> projectsForInvoices(List<SupplierInvoice> invoiceList) {
        if (invoiceList.isEmpty()) {
            return Map.of();
        }
        Set<Long> ids = invoiceList.stream().map(SupplierInvoice::getId).collect(java.util.stream.Collectors.toSet());
        Map<Long, LinkedHashMap<Long, Project>> grouped = new LinkedHashMap<>();
        for (SupplierInvoiceLine line : lines.findForInvoices(ids)) {
            Long invoiceId = line.getSupplierInvoice().getId();
            Project project = line.getProcurementLine().getProcurement().getProject();
            grouped.computeIfAbsent(invoiceId, ignored -> new LinkedHashMap<>()).putIfAbsent(project.getId(), project);
        }
        Map<Long, List<Project>> result = new LinkedHashMap<>();
        invoiceList.forEach(invoice -> result.put(invoice.getId(),
                new ArrayList<>(grouped.getOrDefault(invoice.getId(), new LinkedHashMap<>()).values())));
        return result;
    }

    public List<InvoiceProjectGroup> projectGroups(Long invoiceId) {
        SupplierInvoice invoice = find(invoiceId);
        Map<Long, List<SupplierInvoiceLine>> grouped = new LinkedHashMap<>();
        Map<Long, Project> projects = new LinkedHashMap<>();
        for (SupplierInvoiceLine line : lines(invoiceId)) {
            Project project = line.getProcurementLine().getProcurement().getProject();
            projects.putIfAbsent(project.getId(), project);
            grouped.computeIfAbsent(project.getId(), ignored -> new ArrayList<>()).add(line);
        }
        return projects.values().stream()
                .sorted(Comparator.comparing(Project::getDesignation))
                .map(project -> new InvoiceProjectGroup(project, grouped.get(project.getId()),
                        invoiceSummary(invoice.getCurrencyCode(), grouped.get(project.getId()))))
                .toList();
    }

    @Transactional
    public void deleteFile(Long projectId, Long procurementId, Long id) {
        lockInvoice(id);
        find(projectId, procurementId, id);
        deleteFile(id);
    }

    @Transactional
    public void deleteFile(Long id) {
        lockInvoice(id);
        SupplierInvoice invoice = find(id);
        String storageKey = invoice.getFileStorageName();
        invoice.setFileOriginalName(null);
        invoice.setFileStorageName(null);
        invoice.setFileContentType(null);
        deleteAfterCommit(storageKey);
    }

    public Resource file(Long id) {
        SupplierInvoice invoice = find(id);
        if (!invoice.hasFile()) {
            throw new IllegalArgumentException("Файл счета не прикреплен");
        }
        Resource resource = files.resource(invoice.getFileStorageName());
        if (!resource.exists()) {
            LOGGER.error("Invoice file is missing: invoiceId={}, storageKey={}", id, invoice.getFileStorageName());
            throw new InvoiceFileMissingException("Файл не найден в хранилище");
        }
        return resource;
    }

    public boolean fileExists(SupplierInvoice invoice) {
        return invoice.hasFile() && files.exists(invoice.getFileStorageName());
    }

    private SupplierInvoiceLine requireContextLine(Long projectId, Long procurementId, Long invoiceId, Long lineId) {
        find(projectId, procurementId, invoiceId);
        SupplierInvoiceLine line = lines.findByIdAndSupplierInvoiceId(lineId, invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция счета не найдена"));
        if (!line.getProcurementLine().getProcurement().getId().equals(procurementId)) {
            throw new IllegalArgumentException("Позиция счета относится к другой закупке");
        }
        return line;
    }

    private void normalize(SupplierInvoice invoice) {
        invoice.setInvoiceNumber(trim(invoice.getInvoiceNumber()));
        if (invoice.getInvoiceNumber() == null) {
            throw new IllegalArgumentException("Укажите номер счета");
        }
        if (invoice.getInvoiceDate() == null) {
            throw new IllegalArgumentException("Укажите дату счета");
        }
        if (invoice.getSupplier() == null || invoice.getSupplier().getId() == null) {
            throw new IllegalArgumentException("Укажите поставщика счета");
        }
        invoice.setCurrencyCode(CurrencySupport.normalize(invoice.getCurrencyCode()));
        if (CurrencySupport.DEFAULT_CODE.equals(invoice.getCurrencyCode())) {
            invoice.setExchangeRate(null);
            invoice.setExchangeRateDate(null);
        } else {
            invoice.setExchangeRate(CurrencySupport.validateRate(invoice.getExchangeRate(), invoice.getExchangeRateDate()));
        }
        invoice.setNotes(trim(invoice.getNotes()));
    }

    private InvoiceAmountSummary invoiceSummary(String currencyCode, List<SupplierInvoiceLine> invoiceLines) {
        var money = ProjectCostCalculationService.moneyForLines(invoiceLines);
        BigDecimal total = money.totals().getOrDefault(currencyCode, BigDecimal.ZERO);
        var dates = invoiceLines.stream().map(SupplierInvoiceLine::getPlannedDeliveryDate).filter(java.util.Objects::nonNull).sorted()
                .toList();
        String range = dates.isEmpty()
                ? "Срок не задан"
                : AccountingService.deliveryDates(dates.getFirst(), dates.getLast(),
                        invoiceLines.stream().anyMatch(SupplierInvoiceLine::isPreliminary), dates.size() < invoiceLines.size());
        return new InvoiceAmountSummary(currencyCode, total, money.missingPrices(), range, money.rubles());
    }

    private Map<Long, List<SupplierInvoiceLine>> groupByInvoice(List<SupplierInvoiceLine> invoiceLines) {
        Map<Long, List<SupplierInvoiceLine>> grouped = new LinkedHashMap<>();
        invoiceLines.forEach(line -> grouped.computeIfAbsent(line.getSupplierInvoice().getId(), ignored -> new ArrayList<>()).add(line));
        return grouped;
    }

    private void validateQuantity(BigDecimal value, ProcurementLine procurementLine) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException("Количество должно быть положительным");
        }
        var unit = procurementLine.getProjectItem().getCatalogItem().getMeasurementUnit();
        if (!unit.isValidQuantity(value)) {
            throw new IllegalArgumentException("Количество должно изменяться с шагом "
                    + unit.getQuantityStep().stripTrailingZeros().toPlainString() + " для единицы «" + unit.getName() + "»");
        }
    }

    private void normalizeLine(SupplierInvoiceLine line, LocalDate baseDate) {
        DeliveryTermType type = line.getDeliveryTermType();
        if (type == null) {
            line.setDeliveryTermDays(null);
            line.setPlannedDeliveryDate(null);
            return;
        }
        if (type == DeliveryTermType.FIXED_DATE) {
            line.setDeliveryTermDays(null);
            if (line.getPlannedDeliveryDate() == null) {
                throw new IllegalArgumentException("Укажите плановую дату поставки");
            }
            return;
        }
        if (line.getDeliveryTermDays() == null || line.getDeliveryTermDays() <= 0) {
            throw new IllegalArgumentException("Количество дней срока поставки должно быть больше нуля");
        }
        line.setPlannedDeliveryDate(baseDate == null ? null : calculateDate(baseDate, type, line.getDeliveryTermDays()));
    }

    static LocalDate calculateDate(LocalDate baseDate, DeliveryTermType type, int days) {
        if (type == DeliveryTermType.CALENDAR_DAYS) {
            return baseDate.plusDays(days);
        }
        LocalDate result = baseDate;
        int remaining = days;
        // Step to a working day before skipping whole weeks, including for a weekend
        // start.
        while (remaining > 0 && result.getDayOfWeek().getValue() > 5) {
            result = result.plusDays(1);
            if (result.getDayOfWeek().getValue() <= 5) {
                remaining--;
            }
        }
        result = result.plusWeeks(remaining / 5);
        remaining %= 5;
        while (remaining > 0) {
            result = result.plusDays(1);
            if (result.getDayOfWeek() != java.time.DayOfWeek.SATURDAY
                    && result.getDayOfWeek() != java.time.DayOfWeek.SUNDAY) {
                remaining--;
            }
        }
        return result;
    }

    private void recalculateDeliveryDates(SupplierInvoice invoice) {
        for (SupplierInvoiceLine line : lines.findBySupplierInvoiceIdOrderByIdAsc(invoice.getId())) {
            if (line.getDeliveryTermType() == DeliveryTermType.WORKING_DAYS
                    || line.getDeliveryTermType() == DeliveryTermType.CALENDAR_DAYS) {
                normalizeLine(line, invoice.deliveryBaseDate());
            }
        }
    }

    private void ensureLineQuantityNotBelowReceived(
            SupplierInvoiceLine line,
            SupplierInvoice invoice,
            BigDecimal replacementQuantity) {
        if (invoice.getPaymentSubmittedDate() == null) {
            return;
        }
        if (replacementQuantity.compareTo(deliveryLines.receivedByInvoiceLine(line.getId())) < 0) {
            throw new IllegalStateException("Нельзя уменьшить заказанное количество ниже уже полученного");
        }
    }

    private void ensureOrderedQuantityIsNotReducedBelowReceived(SupplierInvoice invoice, LocalDate paymentSubmittedDate) {
        if (invoice.getPaymentSubmittedDate() == null || paymentSubmittedDate != null) {
            return;
        }
        if (!deliveryLines.totals(Set.of(invoice.getId())).isEmpty()) {
            throw new IllegalStateException("По счёту есть приходы. Нельзя отменить передачу в оплату или удалить счёт");
        }
    }

    public Set<Long> receivable(List<SupplierInvoice> values, Long scope) {
        return values.isEmpty()
                ? Set.of()
                : deliveryLines.openInvoices(
                        values.stream().map(SupplierInvoice::getId).collect(java.util.stream.Collectors.toSet()), scope);
    }

    private StoredFile storeInvoiceFile(SupplierInvoice invoice, MultipartFile file) {
        return storeInvoiceFile(invoice, file, null);
    }

    private StoredFile storeInvoiceFile(SupplierInvoice invoice, MultipartFile file, String currentStorageKey) {
        if (file == null || file.isEmpty()) {
            return null;
        }
        String extension = extension(file.getOriginalFilename());
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Допустимы PDF, изображения, XLS и XLSX");
        }
        String supplierName = invoice.getSupplier().getShortName();
        if (supplierName == null || supplierName.isBlank()) {
            supplierName = invoice.getSupplier().getName();
        }
        String logicalName = supplierName + "_сч" + invoice.getInvoiceNumber() + "_от_" + FILE_DATE.format(invoice.getInvoiceDate());
        List<String> directories = List.of(String.valueOf(invoice.getInvoiceDate().getYear()), supplierName);
        return currentStorageKey == null
                ? files.store(file, "invoices", directories, logicalName)
                : files.replace(file, "invoices", directories, logicalName, currentStorageKey);
    }

    private void applyStoredFile(SupplierInvoice invoice, StoredFile stored) {
        if (stored == null) {
            return;
        }
        invoice.setFileOriginalName(stored.displayFileName());
        invoice.setFileStorageName(stored.storageKey());
        invoice.setFileContentType(stored.contentType());
    }

    private String extension(String name) {
        if (name == null) {
            return "";
        }
        String leaf = name.replace('\\', '/');
        leaf = leaf.substring(leaf.lastIndexOf('/') + 1);
        int dot = leaf.lastIndexOf('.');
        return dot < 0 ? "" : leaf.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private void deleteAfterCommit(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteQuietly(storageKey);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCommit() {
                deleteQuietly(storageKey);
            }
        });
    }

    private void deleteQuietly(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        try {
            files.delete(storageKey);
        } catch (RuntimeException exception) {
            LOGGER.error("Unable to delete managed file: {}", storageKey, exception);
        }
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public static class InvoiceFileMissingException extends IllegalStateException {

        public InvoiceFileMissingException(String message) {
            super(message);
        }
    }
}
