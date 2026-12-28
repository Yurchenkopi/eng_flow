package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.MaterialTransfer;
import ru.yurch.engflow.model.MaterialTransferInvoiceAllocation;
import ru.yurch.engflow.model.MaterialTransferItem;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.MaterialTransferInvoiceAllocationRepository;
import ru.yurch.engflow.repository.MaterialTransferRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;

@Service
@Transactional(readOnly = true)
public class MaterialTransferService {

    private final MaterialTransferRepository transfers;
    private final MaterialTransferInvoiceAllocationRepository allocations;
    private final ProjectService projects;
    private final ProjectItemRepository projectItems;
    private final SupplierInvoiceLineRepository invoiceLines;
    private final OrganizationService organizations;
    private final MaterialTransferExportService exports;
    private final FileStorageService storage;

    private final ContractDemandService demand;

    public MaterialTransferService(
            ContractDemandService demand,
            MaterialTransferRepository transfers,
            MaterialTransferInvoiceAllocationRepository allocations,
            ProjectService projects,
            ProjectItemRepository projectItems,
            SupplierInvoiceLineRepository invoiceLines,
            OrganizationService organizations,
            MaterialTransferExportService exports,
            FileStorageService storage) {
        this.demand = demand;
        this.transfers = transfers;
        this.allocations = allocations;
        this.projects = projects;
        this.projectItems = projectItems;
        this.invoiceLines = invoiceLines;
        this.organizations = organizations;
        this.exports = exports;
        this.storage = storage;
    }

    public List<MaterialTransfer> findByContractLines(java.util.Set<Long> ids) {
        return ids.isEmpty() ? List.of() : transfers.findByContractLine_IdInOrderByTransferDateDescIdDesc(ids);
    }

    public List<MaterialTransfer> findByProject(Long projectId) {
        projects.findById(projectId);
        return transfers.findByProjectIdOrderByTransferDateDescIdDesc(projectId);
    }

    public MaterialTransfer findById(Long id) {
        MaterialTransfer transfer = transfers.findById(id).orElseThrow(() -> new IllegalArgumentException("Накладная не найдена: " + id));
        initializeInvoiceAllocations(transfer);
        return transfer;
    }

    public MaterialTransfer prepareForEdit(Long id) {
        MaterialTransfer transfer = findById(id);
        for (MaterialTransferItem item : transfer.getItems()) {
            java.util.Set<Long> existing = item.getInvoiceAllocations().stream()
                    .map(value -> value.getSupplierInvoiceLine().getId()).collect(Collectors.toSet());
            for (SupplierInvoiceLine line : candidates(transfer.getProject().getId(), item.getProjectItem().getId()).stream()
                    .filter(l -> matches(transfer, l)).toList()) {
                if (!existing.contains(line.getId())) {
                    MaterialTransferInvoiceAllocation allocation = new MaterialTransferInvoiceAllocation();
                    allocation.setSupplierInvoiceLine(line);
                    allocation.setQuantity(BigDecimal.ZERO);
                    item.getInvoiceAllocations().add(allocation);
                }
            }
        }
        return transfer;
    }

    public MaterialTransfer prepare(Long projectId, Collection<Long> itemIds) {
        return prepare(projectId, itemIds, null);
    }

    public MaterialTransfer prepare(Long projectId, Collection<Long> itemIds, Long context) {
        if (itemIds == null || itemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для накладной");
        }
        Project project = projects.findById(projectId);
        MaterialTransfer transfer = new MaterialTransfer();
        transfer.setProject(project);
        transfer.assignContract(demand.require(projectId, context));
        transfer.setTransferDate(LocalDate.now());
        transfer.setRecipientOrganization(new ru.yurch.engflow.model.Organization());
        List<Long> uniqueIds = new ArrayList<>(new LinkedHashSet<>(itemIds));
        Map<Long, List<SupplierInvoiceLine>> candidates = invoiceLines.findForProjectItems(projectId, uniqueIds).stream()
                .filter(l -> matches(transfer, l))
                .collect(Collectors.groupingBy(line -> line.getProcurementLine().getProjectItem().getId(),
                        java.util.LinkedHashMap::new, Collectors.toList()));
        for (Long itemId : uniqueIds) {
            ProjectItem projectItem = findProjectItem(projectId, itemId);
            MaterialTransferItem item = new MaterialTransferItem();
            item.setProjectItem(projectItem);
            item.setQuantity(ContractDemandService.required(projectItem.getRequiredQuantity(), transfer.getContractLine()));
            proposeFifo(item, candidates.getOrDefault(itemId, List.of()), null);
            transfer.getItems().add(item);
        }
        return transfer;
    }

    @Transactional
    public MaterialTransfer create(MaterialTransfer input) {
        Project project = requireProject(input);
        input.setId(null);
        input.assignContract(demand.require(project.getId(), input.getContractLineId()));
        input.setProject(project);
        input.setRecipientOrganization(organizations.selectable(requireRecipient(input).getId(), null));
        validateAndAttach(input, null);
        MaterialTransfer saved = transfers.saveAndFlush(input);
        saveSnapshot(saved);
        return saved;
    }

    @Transactional
    public MaterialTransfer update(Long id, MaterialTransfer input) {
        MaterialTransfer current = findById(id);
        Project project = requireProject(input);
        if (!current.getProject().getId().equals(project.getId())) {
            throw new IllegalArgumentException("Проект накладной нельзя изменить");
        }
        input.setId(id);
        input.assignContract(current.getContractLine());
        input.setProject(project);
        input.setRecipientOrganization(organizations.selectable(requireRecipient(input).getId(), current.getRecipientOrganization()));
        validateAndAttach(input, id);
        current.setTransferDate(input.getTransferDate());
        current.setRecipientOrganization(input.getRecipientOrganization());
        current.setNotes(input.getNotes());
        List<MaterialTransferItem> replacements = input.getItems().stream().map(this::copyItem).toList();
        current.getItems().clear();
        for (MaterialTransferItem item : replacements) {
            current.getItems().add(item);
            item.setMaterialTransfer(current);
        }
        MaterialTransfer saved = transfers.saveAndFlush(current);
        saveSnapshot(saved);
        return saved;
    }

    public List<SupplierInvoiceLine> candidates(Long projectId, Long projectItemId) {
        return invoiceLines.findForProjectItems(projectId, List.of(projectItemId));
    }

    public List<ProjectItem> availableProjectItems(Long transferId) {
        MaterialTransfer transfer = findById(transferId);
        java.util.Set<Long> existing = transfer.getItems().stream()
                .map(item -> item.getProjectItem().getId()).collect(Collectors.toSet());
        return projectItems.findByProjectIdOrderByIdAsc(transfer.getProject().getId()).stream()
                .filter(item -> !existing.contains(item.getId())).toList();
    }

    public void hydrateForForm(MaterialTransfer transfer) {
        if (transfer.getProject() == null || transfer.getProject().getId() == null) {
            return;
        }
        Long projectId = transfer.getProject().getId();
        transfer.setProject(projects.findById(projectId));
        for (MaterialTransferItem item : transfer.getItems()) {
            if (item.getProjectItem() == null || item.getProjectItem().getId() == null) {
                continue;
            }
            item.setProjectItem(findProjectItem(projectId, item.getProjectItem().getId()));
            for (MaterialTransferInvoiceAllocation allocation : item.getInvoiceAllocations()) {
                if (allocation.getSupplierInvoiceLine() != null && allocation.getSupplierInvoiceLine().getId() != null) {
                    SupplierInvoiceLine line = invoiceLines.findById(allocation.getSupplierInvoiceLine().getId())
                            .orElseThrow(() -> new IllegalArgumentException("Строка счета не найдена"));
                    line.getSupplierInvoice().getInvoiceNumber();
                    allocation.setSupplierInvoiceLine(line);
                }
            }
        }
    }

    @Transactional
    public void addItem(Long transferId, Long projectItemId) {
        MaterialTransfer transfer = findById(transferId);
        if (transfer.getItems().stream().anyMatch(item -> item.getProjectItem().getId().equals(projectItemId))) {
            throw new IllegalArgumentException("Позиция уже есть в накладной");
        }
        ProjectItem projectItem = findProjectItem(transfer.getProject().getId(), projectItemId);
        MaterialTransferItem item = new MaterialTransferItem();
        item.setMaterialTransfer(transfer);
        item.setProjectItem(projectItem);
        item.setQuantity(ContractDemandService.required(projectItem.getRequiredQuantity(), transfer.getContractLine()));
        requirePositive(item.getQuantity(), "Количество передачи должно быть положительным");
        proposeFifo(item, candidates(transfer.getProject().getId(), projectItemId).stream().filter(l -> matches(transfer, l)).toList(),
                transferId);
        transfer.getItems().add(item);
        validateAndAttach(transfer, transferId);
        transfers.saveAndFlush(transfer);
        saveSnapshot(transfer);
    }

    @Transactional
    public void removeItem(Long transferId, Long itemId) {
        MaterialTransfer transfer = findById(transferId);
        if (transfer.getItems().size() <= 1) {
            throw new IllegalArgumentException("Накладная должна содержать хотя бы одну позицию");
        }
        if (!transfer.getItems().removeIf(item -> itemId.equals(item.getId()))) {
            throw new IllegalArgumentException("Позиция не принадлежит накладной");
        }
        transfers.saveAndFlush(transfer);
        saveSnapshot(transfer);
    }

    @Transactional
    public void deleteSelected(Long projectId, List<Long> transferIds) {
        projects.findById(projectId);
        if (transferIds == null || transferIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите накладные для удаления");
        }
        List<MaterialTransfer> selected = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(transferIds)) {
            MaterialTransfer transfer = findById(id);
            if (!transfer.getProject().getId().equals(projectId)) {
                throw new IllegalArgumentException("Накладная не принадлежит текущему проекту");
            }
            selected.add(transfer);
        }
        transfers.deleteAll(selected);
        transfers.flush();
    }

    public BigDecimal availableForInvoiceLine(Long lineId, Long transferId) {
        SupplierInvoiceLine line = invoiceLines.findById(lineId)
                .orElseThrow(() -> new IllegalArgumentException("Строка счета не найдена: " + lineId));
        return line.getQuantity().subtract(allocated(lineId, transferId)).max(BigDecimal.ZERO);
    }

    private boolean matches(MaterialTransfer transfer, SupplierInvoiceLine line) {
        return transfer.getContractLineId().equals(line.getProcurementLine().getProcurement().getContractLineId());
    }

    private void proposeFifo(MaterialTransferItem item, List<SupplierInvoiceLine> lines, Long transferId) {
        BigDecimal remaining = item.getQuantity();
        for (SupplierInvoiceLine line : lines) {
            BigDecimal available = line.getQuantity().subtract(allocated(line.getId(), transferId)).max(BigDecimal.ZERO);
            BigDecimal quantity = remaining.min(available);
            MaterialTransferInvoiceAllocation allocation = new MaterialTransferInvoiceAllocation();
            allocation.setMaterialTransferItem(item);
            allocation.setSupplierInvoiceLine(line);
            allocation.setQuantity(quantity);
            item.getInvoiceAllocations().add(allocation);
            if (quantity.signum() > 0) {
                remaining = remaining.subtract(quantity);
            }
            if (remaining.signum() == 0) {
                break;
            }
        }
    }

    private void validateAndAttach(MaterialTransfer transfer, Long currentId) {
        if (transfer.getTransferDate() == null || transfer.getItems() == null || transfer.getItems().isEmpty()) {
            throw new IllegalArgumentException("Укажите дату и хотя бы одну позицию");
        }
        var selected = transfer.getItems().stream().flatMap(item -> item.getInvoiceAllocations().stream())
                .filter(row -> row.getQuantity() != null && row.getQuantity().signum() > 0 && row.getSupplierInvoiceLine() != null)
                .map(row -> row.getSupplierInvoiceLine().getId()).filter(java.util.Objects::nonNull).distinct().toList();
        var currentQuantities = new java.util.HashMap<Long, BigDecimal>();
        if (!selected.isEmpty()) {
            // Share the invoice editor's header lock, in stable order for a transfer
            // spanning multiple invoices.
            invoiceLines.lockInvoicesForLines(selected);
            invoiceLines.currentLineQuantities(selected).forEach(row -> currentQuantities.put((Long) row[0], (BigDecimal) row[1]));
        }
        var usedLines = new java.util.HashSet<Long>();
        for (MaterialTransferItem item : transfer.getItems()) {
            if (item.getProjectItem() == null || item.getProjectItem().getId() == null) {
                throw new IllegalArgumentException("Не выбрана позиция комплектации");
            }
            ProjectItem persisted = findProjectItem(transfer.getProject().getId(), item.getProjectItem().getId());
            requirePositive(item.getQuantity(), "Количество передачи должно быть положительным");
            requireQuantityStep(persisted, item.getQuantity());
            item.setProjectItem(persisted);
            item.setMaterialTransfer(transfer);
            BigDecimal total = BigDecimal.ZERO;

            for (MaterialTransferInvoiceAllocation allocation : item.getInvoiceAllocations()) {
                if (allocation.getQuantity() == null || allocation.getQuantity().signum() == 0) {
                    continue;
                }
                requirePositive(allocation.getQuantity(), "Количество по счету должно быть положительным");
                requireQuantityStep(persisted, allocation.getQuantity());
                Long lineId = allocation.getSupplierInvoiceLine() == null
                        ? null
                        : allocation.getSupplierInvoiceLine().getId();
                SupplierInvoiceLine line = invoiceLines.findById(lineId == null ? -1 : lineId)
                        .orElseThrow(() -> new IllegalArgumentException("Строка счета не найдена"));
                if (!usedLines.add(line.getId())) {
                    throw new IllegalArgumentException("Строка счета указана повторно");
                }
                if (!line.getProcurementLine().getProjectItem().getId().equals(persisted.getId())
                        || !matches(transfer, line) || !line.getProcurementLine().getProcurement().getProject().getId()
                                .equals(transfer.getProject().getId())) {
                    throw new IllegalArgumentException("Строка счета не относится к выбранной позиции проекта");
                }
                var currentQuantity = currentQuantities.get(line.getId());
                if (currentQuantity == null) {
                    throw new IllegalArgumentException("Строка счета не найдена");
                }
                BigDecimal available = currentQuantity.subtract(allocated(line.getId(), currentId));
                if (allocation.getQuantity().compareTo(available) > 0) {
                    throw new IllegalArgumentException("Количество по счету превышает доступный остаток");
                }
                allocation.setSupplierInvoiceLine(line);
                allocation.setMaterialTransferItem(item);
                total = total.add(allocation.getQuantity());
            }
            item.getInvoiceAllocations().removeIf(value -> value.getQuantity() == null || value.getQuantity().signum() == 0);
            if (total.compareTo(item.getQuantity()) > 0) {
                throw new IllegalArgumentException("Распределение по счетам превышает количество передачи");
            }
        }
    }

    private BigDecimal allocated(Long lineId, Long transferId) {
        BigDecimal value = allocations.allocatedExcludingTransfer(lineId, transferId);
        return value == null ? BigDecimal.ZERO : value;
    }

    private Project requireProject(MaterialTransfer transfer) {
        if (transfer.getProject() == null || transfer.getProject().getId() == null) {
            throw new IllegalArgumentException("Не указан проект");
        }
        return projects.findById(transfer.getProject().getId());
    }

    private ru.yurch.engflow.model.Organization requireRecipient(MaterialTransfer transfer) {
        if (transfer.getRecipientOrganization() == null || transfer.getRecipientOrganization().getId() == null) {
            throw new IllegalArgumentException("Выберите организацию-получателя");
        }
        return organizations.findById(transfer.getRecipientOrganization().getId());
    }

    private ProjectItem findProjectItem(Long projectId, Long itemId) {
        return projectItems.findByIdAndProjectId(itemId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция не принадлежит текущему проекту"));
    }

    private void requirePositive(BigDecimal value, String message) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(message);
        }
    }

    private void requireQuantityStep(ProjectItem item, BigDecimal quantity) {
        BigDecimal step = item.getCatalogItem().getQuantityStep();
        if (!MeasurementUnit.matchesStep(quantity, step)) {
            throw new IllegalArgumentException("Количество должно быть кратно шагу "
                    + step.stripTrailingZeros().toPlainString() + " для единицы «" + item.getCatalogItem().getUnit() + "»");
        }
    }

    private void initializeInvoiceAllocations(MaterialTransfer transfer) {
        for (MaterialTransferItem item : transfer.getItems()) {
            for (MaterialTransferInvoiceAllocation allocation : item.getInvoiceAllocations()) {
                SupplierInvoiceLine line = allocation.getSupplierInvoiceLine();
                line.getSupplierInvoice().getInvoiceNumber();
                line.getSupplierInvoice().getInvoiceDate();
            }
        }
    }

    private void saveSnapshot(MaterialTransfer transfer) {
        byte[] content = exports.xlsx(transfer);
        String base = "Материалы_для_накладной_" + transfer.getProject().getDesignation() + "_" + transfer.getTransferDate();
        StoredFile file = storage.replaceGenerated(content, base + ".xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "projects",
                List.of(transfer.getProject().getDesignation(), "Накладные"), base, transfer.getExportStorageKey());
        transfer.setExportStorageKey(file.storageKey());
        transfer.setExportFileName(file.displayFileName());
        transfers.save(transfer);
    }

    private MaterialTransferItem copyItem(MaterialTransferItem source) {
        MaterialTransferItem copy = new MaterialTransferItem();
        copy.setProjectItem(source.getProjectItem());
        copy.setQuantity(source.getQuantity());
        copy.setNotes(source.getNotes());
        for (MaterialTransferInvoiceAllocation sourceAllocation : source.getInvoiceAllocations()) {
            MaterialTransferInvoiceAllocation allocation = new MaterialTransferInvoiceAllocation();
            allocation.setSupplierInvoiceLine(sourceAllocation.getSupplierInvoiceLine());
            allocation.setQuantity(sourceAllocation.getQuantity());
            allocation.setMaterialTransferItem(copy);
            copy.getInvoiceAllocations().add(allocation);
        }
        return copy;
    }
}
