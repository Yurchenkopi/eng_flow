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

    public ProcurementService(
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
        if (projectItemIds == null || projectItemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите хотя бы одну позицию комплектации");
        }
        Organization supplier = requireSupplier(reference(supplierId));
        List<ProjectItem> selected = new ArrayList<>();
        for (Long itemId : new LinkedHashSet<>(projectItemIds)) {
            selected.add(projectItems.findByProjectAndId(projectId, itemId));
        }
        List<String> fullyPlanned = selected.stream()
                .filter(item -> item.getRequiredQuantity().subtract(lines.requestedByProjectItem(item.getId())).signum() <= 0)
                .map(item -> item.getCatalogItem().getName()).toList();
        if (!fullyPlanned.isEmpty()) {
            throw new IllegalArgumentException(
                    "Позиции уже полностью добавлены в предыдущие закупки: " + String.join(", ", fullyPlanned));
        }
        List<String> unlisted = selected.stream()
                .filter(item -> item.getCatalogItem().getItemSuppliers().stream()
                        .noneMatch(relation -> relation.getSupplier().getId().equals(supplierId)))
                .map(item -> item.getCatalogItem().getName()).toList();
        if (!unlisted.isEmpty() && !allowUnlistedSupplier) {
            throw new IllegalArgumentException("У выбранного поставщика не указана связь с позициями: " + String.join(", ", unlisted)
                    + ". Подтвердите осознанное продолжение.");
        }
        Procurement value = new Procurement();
        value.setSupplier(supplier);
        Procurement saved = create(projectId, value);
        for (ProjectItem item : selected) {
            BigDecimal remaining = item.getRequiredQuantity().subtract(lines.requestedByProjectItem(item.getId()));
            if (remaining.signum() <= 0) {
                throw new IllegalArgumentException("Позиция «" + item.getCatalogItem().getName() + "» уже полностью добавлена в закупки");
            }
            ProcurementLine line = new ProcurementLine();
            line.setProjectItem(item);
            line.setRequestedQuantity(remaining);
            addLine(projectId, saved.getId(), line);
        }
        return saved;
    }

    public List<ProjectItem> selectedForConfiguration(
            Long projectId,
            Long supplierId,
            Collection<Long> projectItemIds,
            boolean allowUnlistedSupplier) {
        if (projectItemIds == null || projectItemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите хотя бы одну позицию комплектации");
        }
        requireSupplier(reference(supplierId));
        List<ProjectItem> selected = new ArrayList<>();
        for (Long itemId : new LinkedHashSet<>(projectItemIds)) {
            selected.add(projectItems.findByProjectAndId(projectId, itemId));
        }
        List<String> fullyPlanned = selected.stream()
                .filter(item -> item.getRequiredQuantity().subtract(lines.requestedByProjectItem(item.getId())).signum() <= 0)
                .map(item -> item.getCatalogItem().getName()).toList();
        if (!fullyPlanned.isEmpty()) {
            throw new IllegalArgumentException(
                    "Позиции уже полностью добавлены в предыдущие закупки: " + String.join(", ", fullyPlanned));
        }
        List<String> unlisted = selected.stream()
                .filter(item -> item.getCatalogItem().getItemSuppliers().stream()
                        .noneMatch(relation -> relation.getSupplier().getId().equals(supplierId)))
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
        List<ProjectItem> selected = selectedForConfiguration(projectId, supplierId, projectItemIds, allowUnlistedSupplier);
        if (quantities == null || quantities.size() != selected.size()) {
            throw new IllegalArgumentException("Укажите количество для каждой позиции");
        }
        Procurement value = new Procurement();
        value.setSupplier(reference(supplierId));
        Procurement saved = create(projectId, value);
        for (int i = 0; i < selected.size(); i++) {
            ProcurementLine line = new ProcurementLine();
            line.setProjectItem(selected.get(i));
            line.setRequestedQuantity(quantities.get(i));
            addLine(projectId, saved.getId(), line);
        }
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
    }

    @Transactional
    public void cancelRfqSent(Long projectId, Long id) {
        find(projectId, id).setRfqSentAt(null);
    }

    @Transactional
    public ProcurementLine addLine(Long projectId, Long procurementId, ProcurementLine value) {
        Procurement procurement = find(projectId, procurementId);
        if (value.getProjectItem() == null || value.getProjectItem().getId() == null) {
            throw new IllegalArgumentException("Выберите позицию комплектации");
        }
        ProjectItem item = projectItems.findByProjectAndId(projectId, value.getProjectItem().getId());
        positive(value.getRequestedQuantity(), "Запрашиваемое количество");
        validateStep(value.getRequestedQuantity(), item);
        if (lines.existsByProcurementIdAndProjectItemId(procurementId, item.getId())) {
            throw new IllegalArgumentException("Позиция уже добавлена в эту закупку");
        }
        BigDecimal remaining = item.getRequiredQuantity().subtract(lines.requestedByProjectItem(item.getId()));
        if (value.getRequestedQuantity().compareTo(remaining) > 0) {
            throw new IllegalArgumentException("Количество превышает остаток к запросу: " + remaining.stripTrailingZeros().toPlainString());
        }
        value.setId(null);
        value.setProcurement(procurement);
        value.setProjectItem(item);
        value.setNotes(trim(value.getNotes()));
        return lines.save(value);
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
        Long projectItemId = line.getProjectItem().getId();
        BigDecimal otherPlanned = lines.requestedByProjectItem(projectItemId).subtract(line.getRequestedQuantity());
        BigDecimal maxAllowed = projectItems.requiredQuantity(projectItemId).subtract(otherPlanned);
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
        Long projectItemId = line.getProjectItem().getId();
        return projectItems.requiredQuantity(projectItemId)
                .subtract(lines.requestedByProjectItem(projectItemId).subtract(line.getRequestedQuantity()));
    }

    public boolean isLineQuantityEditable(ProcurementLine line) {
        return lines.existsByIdAndProcurementRfqSentAtIsNull(line.getId()) && !invoiceLines.existsByProcurementLineId(line.getId());
    }

    public ProcurementProgress progress(ProjectItem item) {
        BigDecimal planned = lines.requestedByProjectItem(item.getId());
        BigDecimal requested = lines.requestedSentByProjectItem(item.getId());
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
        items.forEach(item -> result.put(item.getId(), progress(item)));
        return result;
    }

    public ProcurementStatus status(Procurement value) {
        BigDecimal ordered = invoiceLines.orderedByProcurement(value.getId());
        BigDecimal received = deliveryLines.receivedByProcurement(value.getId());
        BigDecimal planned = lines.requestedByProcurement(value.getId());
        if (received.signum() > 0) {
            return ordered.signum() > 0 && received.compareTo(ordered) >= 0
                    ? ProcurementStatus.RECEIVED
                    : ProcurementStatus.PARTIALLY_RECEIVED;
        }
        if (ordered.signum() > 0) {
            return ordered.compareTo(planned) >= 0 ? ProcurementStatus.ORDERED : ProcurementStatus.PARTIALLY_ORDERED;
        }
        return value.getRfqSentAt() != null && planned.signum() > 0
                ? ProcurementStatus.REQUESTED
                : planned.signum() > 0 ? ProcurementStatus.PLANNED : ProcurementStatus.NOT_PLANNED;
    }

    @Transactional
    public void delete(Long projectId, Long id) {
        if (invoiceLines.lockPaymentStates(id).contains(true)) {
            throw new IllegalStateException("Закупку нельзя удалить, в ней есть оплаченный счёт");
        }
        Procurement procurement = find(projectId, id);
        if (invoiceLines.findByProcurementId(id).stream()
                .anyMatch(line -> materialTransferAllocations.existsBySupplierInvoiceLineId(line.getId()))) {
            throw new IllegalStateException(
                    "Закупку нельзя удалить: позиции ее счетов используются в накладной. "
                            + "Сначала измените распределение по счетам в накладной");
        }
        deliveryLines.deleteByDeliveryProcurementId(id);
        deliveryLines.flush();
        deliveries.deleteByProcurementId(id);
        deliveries.flush();
        invoiceLines.deleteAll(invoiceLines.findByProcurementId(id));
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
