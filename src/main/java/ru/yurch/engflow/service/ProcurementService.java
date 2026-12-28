package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.repository.ProcurementLineRepository;
import ru.yurch.engflow.repository.ProcurementRepository;
import ru.yurch.engflow.repository.MaterialTransferInvoiceAllocationRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;
import ru.yurch.engflow.repository.SupplierDeliveryLineRepository;
import ru.yurch.engflow.repository.SupplierDeliveryRepository;

@Service
@Transactional(readOnly = true)
public class ProcurementService {

    private final ProcurementRepository procurements;
    private final ProcurementLineRepository lines;
    private final SupplierInvoiceRepository invoices;
    private final SupplierInvoiceLineRepository invoiceLines;
    private final SupplierDeliveryRepository deliveries;
    private final SupplierDeliveryLineRepository deliveryLines;
    private final MaterialTransferInvoiceAllocationRepository materialTransferAllocations;
    private final ProjectService projects;
    private final ProjectItemService projectItems;
    private final OrganizationService organizations;
    private final ProjectRepository projectRepository;

    private final ContractDemandService demand;

    public ProcurementService(
            ContractDemandService demand,
            ProcurementRepository procurements,
            ProcurementLineRepository lines,
            SupplierInvoiceRepository invoices,
            SupplierInvoiceLineRepository invoiceLines,
            SupplierDeliveryRepository deliveries,
            SupplierDeliveryLineRepository deliveryLines,
            MaterialTransferInvoiceAllocationRepository materialTransferAllocations,
            ProjectService projects,
            ProjectItemService projectItems,
            OrganizationService organizations,
            ProjectRepository projectRepository) {
        this.demand = demand;
        this.procurements = procurements;
        this.lines = lines;
        this.invoices = invoices;
        this.invoiceLines = invoiceLines;
        this.deliveries = deliveries;
        this.deliveryLines = deliveryLines;
        this.materialTransferAllocations = materialTransferAllocations;
        this.projects = projects;
        this.projectItems = projectItems;
        this.organizations = organizations;
        this.projectRepository = projectRepository;
    }

    public List<Procurement> findByContractLines(java.util.Set<Long> ids) {
        return ids.isEmpty() ? List.of() : procurements.findByContractLine_IdInAndDeletedAtIsNullOrderByCreatedAtDesc(ids);
    }

    public List<Procurement> findByProject(Long projectId) {
        projects.findById(projectId);
        return procurements.findActiveByProjectId(projectId);
    }

    public Procurement find(Long projectId, Long id) {
        return procurements.findActiveByIdAndProjectId(id, projectId).orElseThrow(() -> new IllegalArgumentException("Закупка не найдена"));
    }

    public List<Procurement> findByProject(Long projectId, String sort, String direction) {
        Comparator<Procurement> comparator = switch (sort) {
            case "supplier" -> Comparator.comparing(value -> {
                Organization supplier = value.getSupplier();
                String shortName = supplier.getShortName();
                return shortName == null || shortName.isBlank() ? supplier.getName() : shortName;
            }, String.CASE_INSENSITIVE_ORDER);
            case "sequence" -> Comparator.comparing(Procurement::getSequenceNumber);
            case "status" -> Comparator.comparing(this::status);
            default -> Comparator.comparing(Procurement::getCreatedAt);
        };
        if ("desc".equals(direction)) {
            comparator = comparator.reversed();
        }
        return findByProject(projectId).stream().sorted(comparator.thenComparing(Procurement::getId)).toList();
    }

    public List<ProcurementLine> lines(Long procurementId) {
        return lines.findByProcurementIdOrderByIdAsc(procurementId);
    }

    public List<SupplierInvoice> invoices(Long procurementId) {
        return invoices.findByProcurementId(procurementId);
    }

    public long lineCount(Long procurementId) {
        return lines.countByProcurementId(procurementId);
    }

    public long invoiceCount(Long procurementId) {
        return invoices.countByProcurementId(procurementId);
    }

    @Transactional
    public Procurement create(Long projectId, Procurement value) {
        value.setId(null);
        value.setProject(projectRepository.findByIdForUpdate(projectId)
                .orElseThrow(() -> new IllegalArgumentException("Проект не найден: " + projectId)));
        Long context = value.getContractLineId();
        if (context == null && !demand.active(projectId).isEmpty()) {
            throw new IllegalArgumentException("Выберите договор или явно укажите предварительную закупку");
        }
        if (context != null && context != 0) {
            value.assignContract(demand.require(projectId, context));
        } else {
            value.setContractLineId(null);
        }
        Organization supplier = requireSupplier(value.getSupplier());
        value.setSupplier(supplier);
        value.setSequenceNumber(procurements.maxSequenceNumber(projectId, supplier.getId()) + 1);
        value.setNotes(trim(value.getNotes()));
        return procurements.save(value);
    }

    @Transactional
    public Procurement createFromConfiguration(
            Long projectId,
            Long supplierId,
            Collection<Long> projectItemIds,
            boolean allowUnlistedSupplier) {
        var items = selectedForConfiguration(projectId, supplierId, projectItemIds, allowUnlistedSupplier);
        return createFromConfiguration(projectId, supplierId, List.copyOf(projectItemIds),
                items.stream().map(i -> remaining(i, null)).toList(), allowUnlistedSupplier);
    }

    public List<ProjectItem> selectedForConfiguration(
            Long projectId,
            Long supplierId,
            Collection<Long> projectItemIds,
            boolean allowUnlistedSupplier) {
        return selectedForConfiguration(projectId, supplierId, projectItemIds, allowUnlistedSupplier, null);
    }

    public List<ProjectItem> selectedForConfiguration(
            Long projectId,
            Long supplierId,
            Collection<Long> projectItemIds,
            boolean allowUnlistedSupplier,
            Long context) {
        var contract = context == null || context == 0 ? null : demand.require(projectId, context);
        if (projectItemIds == null || projectItemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите хотя бы одну позицию комплектации");
        }
        requireSupplier(reference(supplierId));
        var byId = projectItems.findByProject(projectId).stream()
                .collect(java.util.stream.Collectors.toMap(ProjectItem::getId, item -> item));
        List<ProjectItem> selected = new ArrayList<>();
        for (Long itemId : new LinkedHashSet<>(projectItemIds)) {
            var item = byId.get(itemId);
            if (item == null) {
                throw new IllegalArgumentException("Позиция проекта не найдена: " + itemId);
            }
            selected.add(item);
        }
        var remaining = remainingByItems(selected, contract);
        List<String> fullyPlanned = selected.stream()
                .filter(item -> remaining.getOrDefault(item.getId(), BigDecimal.ZERO).signum() <= 0)
                .map(item -> item.getCatalogItem().getName()).toList();
        if (!fullyPlanned.isEmpty()) {
            throw new IllegalArgumentException(
                    "Позиции уже полностью добавлены в предыдущие закупки: " + String.join(", ", fullyPlanned));
        }
        List<String> unlisted = selected.stream()
                .filter(item -> !listedForSupplier(item, supplierId))
                .map(item -> item.getCatalogItem().getName()).toList();
        if (!unlisted.isEmpty() && !allowUnlistedSupplier) {
            throw new IllegalArgumentException("У выбранного поставщика не указана связь с позициями: " + String.join(", ", unlisted)
                    + ". Подтвердите осознанное продолжение.");
        }
        return selected;
    }

    @Transactional
    public Procurement createFromConfiguration(
            Long projectId,
            Long supplierId,
            List<Long> projectItemIds,
            List<BigDecimal> quantities,
            boolean allowUnlistedSupplier) {
        return createFromConfiguration(projectId, supplierId, projectItemIds, quantities, allowUnlistedSupplier, null);
    }

    @Transactional
    public Procurement createFromConfiguration(
            Long projectId,
            Long supplierId,
            List<Long> projectItemIds,
            List<BigDecimal> quantities,
            boolean allowUnlistedSupplier,
            Long context) {
        projectRepository.findByIdForUpdate(projectId).orElseThrow();
        lockItems(projectItemIds);
        var selected = selectedForConfiguration(projectId, supplierId, projectItemIds, allowUnlistedSupplier, context);
        if (quantities == null || quantities.size() != selected.size()) {
            throw new IllegalArgumentException("Укажите количество для каждой позиции");
        }
        Procurement value = new Procurement();
        value.setContractLineId(context);
        value.setSupplier(reference(supplierId));
        Procurement saved = create(projectId, value);
        var remaining = remainingByItems(selected, saved.getContractLine());
        List<ProcurementLine> values = new ArrayList<>();
        for (int i = 0; i < selected.size(); i++) {
            ProjectItem item = selected.get(i);
            BigDecimal quantity = quantities.get(i);
            positive(quantity, "Запрашиваемое количество");
            validateStep(quantity, item);
            if (quantity.compareTo(remaining.getOrDefault(item.getId(), BigDecimal.ZERO)) > 0) {
                throw new IllegalArgumentException("Количество превышает остаток к запросу для " + item.getCatalogItem().getName());
            }
            ProcurementLine line = new ProcurementLine();
            line.setProcurement(saved);
            line.setProjectItem(item);
            line.setRequestedQuantity(quantity);
            values.add(line);
        }
        lines.saveAll(values);
        return saved;
    }

    @Transactional
    public Procurement update(Long projectId, Long id, Procurement value) {
        Procurement current = find(projectId, id);
        Organization supplier = requireSupplier(value.getSupplier(), current.getSupplier());
        if (!supplier.getId().equals(current.getSupplier().getId()) && !invoiceLines.findByProcurementId(id).isEmpty()) {
            throw new IllegalStateException("Нельзя изменить поставщика закупки, пока ее позиции входят в счета");
        }
        current.setSupplier(supplier);
        current.setNotes(trim(value.getNotes()));
        return procurements.save(current);
    }

    @Transactional
    public void markRfqSent(Long projectId, Long id) {
        find(projectId, id).setRfqSentAt(Instant.now());
        // Coverage reads include JDBC-backed historical request snapshots.
        procurements.flush();
    }

    @Transactional
    public void cancelRfqSent(Long projectId, Long id) {
        find(projectId, id).setRfqSentAt(null);
        procurements.flush();
    }

    public record AvailableItem(ProjectItem item, BigDecimal remaining) {
    }

    public record RequestedItem(Long itemId, BigDecimal quantity) {
    }

    public List<AvailableItem> availableItems(Long projectId, Long scope, Long supplierId, Long procurementId) {
        var contract = scope == null || scope == 0 ? null : demand.require(projectId, scope);
        var supplier = requireSupplier(reference(supplierId), procurementId == null ? null : find(projectId, procurementId).getSupplier());
        var available = projectItems.search(projectId, null, null, supplier.getId(), "name", "asc");
        var existing = procurementId == null
                ? java.util.Set.<Long>of()
                : lines(procurementId).stream()
                        .map(l -> l.getProjectItem().getId()).collect(java.util.stream.Collectors.toSet());
        var remaining = remainingByItems(available, contract);
        return available.stream().filter(i -> !existing.contains(i.getId()))
                .map(i -> new AvailableItem(i, remaining.getOrDefault(i.getId(), BigDecimal.ZERO)))
                .filter(i -> i.remaining().signum() > 0).toList();
    }

    private void lockItems(Collection<Long> ids) {
        if (ids != null && !ids.isEmpty()) {
            new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).queryForList(
                    "select id from project_items where id in (:ids) order by id for update", Map.of("ids", ids), Long.class);
        }
    }

    private Map<Long, BigDecimal> remainingByItems(List<ProjectItem> items, ru.yurch.engflow.model.ContractLine contract) {
        if (items.isEmpty()) {
            return Map.of();
        }
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            lines.flush();
        }
        if (contract == null) {
            var progress = progressFor(items);
            return items.stream().collect(java.util.stream.Collectors.toMap(ProjectItem::getId,
                    i -> i.getRequiredQuantity().subtract(progress.get(i.getId()).plannedQuantity()).max(BigDecimal.ZERO)));
        }
        return demand.calculate(List.of(contract), ru.yurch.engflow.model.ContractStatus.ACTIVE).products().stream()
                .flatMap(p -> p.parts().stream()).collect(java.util.stream.Collectors.toMap(
                        ru.yurch.engflow.service.ContractDemandService.Contribution::itemId, c -> c.balance().unplanned()));
    }

    @Transactional
    public Procurement createWithLines(Long projectId, Procurement value, List<RequestedItem> requested) {
        Procurement saved = create(projectId, value);
        if (!requested.isEmpty()) {
            addLines(projectId, saved.getId(), requested);
        }
        return saved;
    }

    @Transactional
    public void addLines(Long projectId, Long id, List<RequestedItem> requested) {
        projectRepository.findByIdForUpdate(projectId).orElseThrow();
        Procurement order = find(projectId, id);
        if (order.getRfqSentAt() != null) {
            throw new IllegalStateException("Отмените отметку об отправке запроса перед массовым добавлением");
        }
        if (requested.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для добавления");
        }
        lockItems(requested.stream().map(RequestedItem::itemId).toList());
        var available = availableItems(projectId, order.getContractLineId(), order.getSupplier().getId(), id).stream()
                .collect(java.util.stream.Collectors.toMap(a -> a.item().getId(), a -> a));
        var added = new LinkedHashSet<Long>();
        List<ProcurementLine> values = new ArrayList<>();
        for (var entry : requested) {
            var option = available.get(entry.itemId());
            if (option == null || !added.add(entry.itemId())) {
                throw new IllegalArgumentException("Позиция уже добавлена, не относится к поставщику или потребность изменилась");
            }
            positive(entry.quantity(), "Запрашиваемое количество");
            validateStep(entry.quantity(), option.item());
            if (entry.quantity().compareTo(option.remaining()) > 0) {
                throw new IllegalArgumentException("Изменился остаток для изделия " + option.item().getCatalogItem().getName()
                        + ": " + option.remaining().stripTrailingZeros().toPlainString());
            }
            ProcurementLine row = new ProcurementLine();
            row.setProcurement(order);
            row.setProjectItem(option.item());
            row.setRequestedQuantity(entry.quantity());
            values.add(row);
        }
        lines.saveAll(values);
    }

    @Transactional
    public ProcurementLine addLine(Long projectId, Long procurementId, ProcurementLine value) {
        return addLine(projectId, procurementId, value, false);
    }

    @Transactional
    public ProcurementLine addLine(Long projectId, Long procurementId, ProcurementLine value, boolean allowUnlistedSupplier) {
        Procurement procurement = find(projectId, procurementId);
        if (value.getProjectItem() == null || value.getProjectItem().getId() == null) {
            throw new IllegalArgumentException("Выберите позицию комплектации");
        }
        ProjectItem item = projectItems.findByProjectAndId(projectId, value.getProjectItem().getId());
        if (!allowUnlistedSupplier && !listedForSupplier(item, procurement.getSupplier().getId())) {
            throw new IllegalArgumentException("Для изделия не указан поставщик этой закупки");
        }
        positive(value.getRequestedQuantity(), "Запрашиваемое количество");
        validateStep(value.getRequestedQuantity(), item);
        if (lines.existsByProcurementIdAndProjectItemId(procurementId, item.getId())) {
            throw new IllegalArgumentException("Позиция уже добавлена в эту закупку");
        }
        projectRepository.findByIdForUpdate(projectId).orElseThrow();
        BigDecimal remaining = remaining(item, procurement.getContractLine());
        if (value.getRequestedQuantity().compareTo(remaining) > 0) {
            throw new IllegalArgumentException("Количество превышает остаток к запросу: " + remaining.stripTrailingZeros().toPlainString());
        }
        value.setId(null);
        value.setProcurement(procurement);
        value.setProjectItem(item);
        value.setNotes(trim(value.getNotes()));
        return lines.save(value);
    }

    private boolean listedForSupplier(ProjectItem item, Long supplierId) {
        return item.getCatalogItem().getItemSuppliers().stream()
                .anyMatch(relation -> relation.getSupplier().getId().equals(supplierId));
    }

    @Transactional
    public ProcurementLine updateLineQuantity(Long projectId, Long procurementId, Long lineId, BigDecimal requestedQuantity) {
        Procurement procurement = find(projectId, procurementId);
        ProcurementLine line = lines.findByIdAndProcurementId(lineId, procurementId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция закупки не найдена"));
        if (procurement.getRfqSentAt() != null || invoiceLines.existsByProcurementLineId(lineId)) {
            throw new IllegalStateException("Количество нельзя изменить после отправки запроса или добавления позиции в счет");
        }
        positive(requestedQuantity, "Запрашиваемое количество");
        validateStep(requestedQuantity, line.getProjectItem());

        projectRepository.findByIdForUpdate(projectId).orElseThrow();
        BigDecimal maxAllowed = maxAllowed(line);
        if (requestedQuantity.compareTo(maxAllowed) > 0) {
            throw new IllegalArgumentException(
                    "Количество превышает допустимый остаток: " + maxAllowed.stripTrailingZeros().toPlainString());
        }
        line.setRequestedQuantity(requestedQuantity);
        return lines.save(line);
    }

    @Transactional
    public void deleteLine(Long projectId, Long procurementId, Long lineId) {
        Procurement procurement = find(projectId, procurementId);
        ProcurementLine line = lines.findByIdAndProcurementId(lineId, procurementId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция закупки не найдена"));
        if (procurement.getRfqSentAt() != null) {
            throw new IllegalStateException("Сначала отмените отметку об отправке запроса");
        }
        if (invoiceLines.existsByProcurementLineId(lineId)) {
            throw new IllegalStateException("Позицию нельзя удалить, пока она используется в счете");
        }
        lines.delete(line);
    }

    public BigDecimal maxAllowed(ProcurementLine line) {

        return remaining(line.getProjectItem(), line.getProcurement().getContractLine()).add(line.getRequestedQuantity());
    }

    public boolean isLineQuantityEditable(ProcurementLine line) {
        return lines.existsByIdAndProcurementRfqSentAtIsNull(line.getId()) && !invoiceLines.existsByProcurementLineId(line.getId());
    }

    public ru.yurch.engflow.model.ContractLine context(Long project, Long scope) {
        return demand.require(project, scope);
    }

    public record Comparison(Long line, String number, String product, BigDecimal required, BigDecimal planned, BigDecimal quantity) {

        public boolean exceeds() {
            return planned.add(quantity).compareTo(required) > 0;
        }
    }

    public List<Comparison> comparison(Long project, List<ProcurementLine> selected) {
        var rows = demand.calculate(demand.active(project), ru.yurch.engflow.model.ContractStatus.ACTIVE);
        var quantities = selected.stream().collect(java.util.stream.Collectors.toMap(l -> l.getProjectItem().getId(),
                ProcurementLine::getRequestedQuantity));
        return rows.products().stream().flatMap(p -> p.parts().stream().filter(c -> quantities.containsKey(c.itemId()))
                .map(c -> new Comparison(c.lineId(), c.number(), p.designation(), c.required(), c.balance().planned(),
                        quantities.get(c.itemId()))))
                .toList();
    }

    public BigDecimal remaining(ProjectItem item, ru.yurch.engflow.model.ContractLine contract) {
        return ContractDemandService.required(projectItems.requiredQuantity(item.getId()), contract)
                .subtract(lines.plannedInContext(item.getId(), contract == null ? 0L : contract.getId()));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Transactional
    public void bindContract(Long projectId, Long id, Long lineId) {
        projectRepository.findByIdForUpdate(projectId).orElseThrow();
        jdbc.queryForList("select id from procurements where id=? for update", id);
        var order = find(projectId, id);
        if (order.getContractLine() != null
                || invoices(id).stream().anyMatch(i -> i.getPaymentSubmittedDate() != null || i.getPaidDate() != null)) {
            throw new IllegalArgumentException("Нельзя изменить принадлежность закупки");
        }
        var contract = demand.require(projectId, lineId);
        for (var row : lines(id)) {
            if (row.getRequestedQuantity().compareTo(remaining(row.getProjectItem(), contract)) > 0) {
                throw new IllegalArgumentException("Превышена потребность. Сначала скорректируйте количество закупки");
            }
        }
        order.assignContract(contract);
    }

    public ProcurementProgress progress(ProjectItem item) {
        BigDecimal planned = lines.requestedByProjectItem(item.getId());
        BigDecimal requested = jdbc.queryForObject("select coalesce(sum(covered),0) from rfq_demand_coverage where project_item_id=?",
                BigDecimal.class, item.getId());
        BigDecimal ordered = invoiceLines.orderedByProjectItem(item.getId());
        BigDecimal received = deliveryLines.receivedByProjectItem(item.getId());
        return progress(item.getRequiredQuantity(), planned, requested, ordered, received);
    }

    static ProcurementProgress progress(
            BigDecimal required,
            BigDecimal planned,
            BigDecimal requested,
            BigDecimal ordered,
            BigDecimal received) {
        ProcurementStatus status;
        if (received.signum() > 0) {
            status = received.compareTo(required) >= 0 ? ProcurementStatus.RECEIVED : ProcurementStatus.PARTIALLY_RECEIVED;
        } else if (ordered.signum() > 0) {
            status = ordered.compareTo(required) >= 0 ? ProcurementStatus.ORDERED : ProcurementStatus.PARTIALLY_ORDERED;
        } else if (requested.signum() > 0) {
            status = requested.compareTo(required) >= 0 ? ProcurementStatus.REQUESTED : ProcurementStatus.PARTIALLY_REQUESTED;
        } else if (planned.signum() > 0) {
            status = ProcurementStatus.PLANNED;
        } else {
            status = ProcurementStatus.NOT_PLANNED;
        }
        return new ProcurementProgress(status, planned, requested, ordered, received, required);
    }

    public Map<Long, ProcurementProgress> progressFor(Collection<ProjectItem> items) {
        Map<Long, ProcurementProgress> result = new LinkedHashMap<>();
        if (items.isEmpty()) {
            return result;
        }
        var values = new java.util.HashMap<Long, BigDecimal[]>();
        String sql = """
                select l.project_item_id,sum(l.requested_quantity),
                   sum(coalesce(v.covered,0))
                from procurement_lines l join procurements p on p.id=l.procurement_id
                left join rfq_purchase_coverage v on v.procurement_id=p.id and v.project_item_id=l.project_item_id
                where p.project_id=? and p.deleted_at is null and p.contract_line_id is null group by l.project_item_id
                """;
        jdbc.query(sql, rs -> {
            values.put(rs.getLong(1), new BigDecimal[]{rs.getBigDecimal(2), rs.getBigDecimal(3)});
        },
                items.iterator().next().getProject().getId());
        for (var item : items) {
            var v = values.getOrDefault(item.getId(), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            result.put(item.getId(), progress(item.getRequiredQuantity(), v[0], v[1], BigDecimal.ZERO, BigDecimal.ZERO));
        }
        return result;
    }

    public ProcurementStatus status(Procurement value) {
        return documentStatus(requestedFor(value.getId()), lines.requestedByProcurement(value.getId()),
                invoiceLines.orderedByProcurement(value.getId()),
                deliveryLines.receivedByProcurement(value.getId()));
    }

    public BigDecimal requestedFor(Long id) {
        return jdbc.queryForObject("select coalesce(sum(covered),0) from rfq_purchase_coverage where procurement_id=?", BigDecimal.class,
                id);
    }

    public Map<Long, ProcurementStatus> statusesFor(List<Procurement> orders) {
        if (orders.isEmpty()) {
            return Map.of();
        }
        var ids = orders.stream().map(Procurement::getId).toList();
        var rows = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).query("""
                select p.id, coalesce(l.qty,0), coalesce(b.qty,0), coalesce(d.qty,0),
                  coalesce((select sum(v.covered) from rfq_purchase_coverage v where v.procurement_id=p.id),0)
                from procurements p
                left join (select procurement_id,sum(requested_quantity) qty from procurement_lines group by procurement_id) l
                    on l.procurement_id=p.id
                left join (select pl.procurement_id,sum(il.quantity) qty from supplier_invoice_lines il
                    join supplier_invoices i on i.id=il.supplier_invoice_id join procurement_lines pl on pl.id=il.procurement_line_id
                    where i.payment_submitted_date is not null group by pl.procurement_id) b on b.procurement_id=p.id
                left join (select pl.procurement_id,sum(dl.quantity) qty from supplier_delivery_lines dl
                    join procurement_lines pl on pl.id=dl.procurement_line_id group by pl.procurement_id) d on d.procurement_id=p.id
                where p.id in (:ids)
                """, Map.of("ids", ids), (rs, n) -> Map.entry(rs.getLong(1),
                List.of(rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5))));
        var values = rows.stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        return orders.stream().collect(java.util.stream.Collectors.toMap(Procurement::getId, p -> {
            var amounts = values.get(p.getId());
            return documentStatus(amounts.get(3), amounts.get(0), amounts.get(1), amounts.get(2));
        }));
    }

    private ProcurementStatus documentStatus(BigDecimal requested, BigDecimal planned, BigDecimal ordered, BigDecimal received) {
        if (received.signum() > 0) {
            return ordered.signum() > 0 && received.compareTo(ordered) >= 0
                    ? ProcurementStatus.RECEIVED
                    : ProcurementStatus.PARTIALLY_RECEIVED;
        }
        if (ordered.signum() > 0) {
            return ordered.compareTo(planned) >= 0 ? ProcurementStatus.ORDERED : ProcurementStatus.PARTIALLY_ORDERED;
        }
        return progress(planned, planned, requested, ordered, received).status();
    }

    @Transactional
    public void delete(Long projectId, Long id) {
        if (invoiceLines.lockPaymentStates(id).contains(true)) {
            throw new IllegalStateException("Закупку нельзя удалить, в ней есть оплаченный счёт");
        }
        Procurement procurement = find(projectId, id);
        var billed = invoiceLines.findByProcurementId(id);
        billed.stream().map(line -> line.getSupplierInvoice().getId()).distinct()
                .forEach(invoiceId -> InvoiceMailStore.requireNotSending(jdbc, invoiceId));
        if (billed.stream().anyMatch(line -> materialTransferAllocations.existsBySupplierInvoiceLineId(line.getId()))) {
            throw new IllegalStateException(
                    "Закупку нельзя удалить: позиции ее счетов используются в накладной. "
                            + "Сначала измените распределение по счетам в накладной");
        }
        if (deliveryLines.receivedByProcurement(id).signum() > 0) {
            throw new IllegalStateException("Нельзя удалить закупку с приходами");
        }
        invoiceLines.deleteAll(billed);
        invoiceLines.flush();
        lines.deleteByProcurementId(id);
        procurement.setDeletedAt(Instant.now());
    }

    private Organization reference(Long id) {
        Organization value = new Organization();
        value.setId(id);
        return value;
    }

    private Organization requireSupplier(Organization reference) {
        return requireSupplier(reference, null);
    }

    private Organization requireSupplier(Organization reference, Organization current) {
        if (reference == null || reference.getId() == null) {
            throw new IllegalArgumentException("Выберите поставщика");
        }
        Organization supplier = organizations.findById(reference.getId());
        if (supplier.getArchivedAt() != null && (current == null || !supplier.getId().equals(current.getId()))) {
            throw new IllegalArgumentException("Поставщик в архиве. Сначала восстановите его");
        }
        if (!supplier.getRoles().contains(OrganizationRole.SUPPLIER)) {
            throw new IllegalArgumentException("Организация не имеет роли поставщика");
        }
        return supplier;
    }

    private void positive(BigDecimal value, String label) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(label + " должно быть положительным");
        }
    }

    private void validateStep(BigDecimal value, ProjectItem item) {
        BigDecimal step = item.getCatalogItem().getQuantityStep();
        if (value.remainder(step).signum() != 0) {
            throw new IllegalArgumentException("Количество должно изменяться с шагом " + step.stripTrailingZeros().toPlainString()
                    + " для единицы «" + item.getCatalogItem().getUnit() + "»");
        }
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
