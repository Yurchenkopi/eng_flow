package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.ItemSupplier;
import ru.yurch.engflow.model.MaterialTransferItem;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.ProjectAssembly;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.repository.MaterialTransferItemRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;

@Service
@Transactional(readOnly = true)
public class ProjectItemService {

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final ProjectItemRepository repository;
    private final ProjectService projectService;
    private final CatalogItemService catalogItemService;
    private final ProjectAssemblyService assemblyService;
    private final ProjectSubsectionService subsectionService;
    private final ru.yurch.engflow.repository.TransferActItemRepository transferActItems;
    private final ru.yurch.engflow.repository.ProcurementLineRepository procurementLines;
    private final MaterialTransferItemRepository materialTransferItems;

    public ProjectItemService(
            ProjectItemRepository repository,
            ProjectService projectService,
            CatalogItemService catalogItemService,
            ProjectAssemblyService assemblyService,
            ProjectSubsectionService subsectionService,
            ru.yurch.engflow.repository.TransferActItemRepository transferActItems,
            ru.yurch.engflow.repository.ProcurementLineRepository procurementLines,
            MaterialTransferItemRepository materialTransferItems) {
        this.repository = repository;
        this.projectService = projectService;
        this.catalogItemService = catalogItemService;
        this.assemblyService = assemblyService;
        this.subsectionService = subsectionService;
        this.transferActItems = transferActItems;
        this.procurementLines = procurementLines;
        this.materialTransferItems = materialTransferItems;
    }

    public List<ProjectItem> findByProject(Long projectId) {
        List<ProjectItem> items = repository.findByProjectIdOrderByIdAsc(projectId);
        initializeSuppliers(items);
        return items;
    }

    public Optional<ProjectItem> findExisting(Long projectId, Long catalogItemId) {
        return catalogItemId == null ? Optional.empty() : repository.findByProjectIdAndCatalogItemId(projectId, catalogItemId);
    }

    public List<ProjectItem> search(Long projectId, String query, Long assemblyId, Long supplierId, String sort, String direction) {
        List<ProjectItem> result = repository.search(projectId, query == null ? "" : query.trim(), assemblyId, supplierId, Sort.by("id"));
        initializeSuppliers(result);
        Comparator<ProjectItem> comparator = switch (sort == null ? "" : sort) {
            case "designation" ->
                Comparator.comparing(i -> Objects.toString(i.getCatalogItem().getDesignation(), ""), String.CASE_INSENSITIVE_ORDER);
            case "manufacturer" ->
                Comparator.comparing(i -> Objects.toString(i.getCatalogItem().getManufacturer(), ""), String.CASE_INSENSITIVE_ORDER);
            case "quantity" -> Comparator.comparing(ProjectItem::getRequiredQuantity);
            case "assembly" -> Comparator.comparing(this::assemblyNames, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparing(i -> i.getCatalogItem().getName(), String.CASE_INSENSITIVE_ORDER);
        };
        if ("desc".equalsIgnoreCase(direction)) {
            comparator = comparator.reversed();
        }
        result.sort(comparator.thenComparing(ProjectItem::getId));
        return result;
    }

    public java.util.Map<Long, Long> catalogUsageCounts() {
        return repository.catalogUsageCounts().stream().collect(java.util.stream.Collectors.toMap(
                row -> (Long) row[0], row -> (Long) row[1]));
    }

    public long countProjectsUsingCatalogItem(Long catalogItemId) {
        return repository.countProjectsUsingCatalogItem(catalogItemId);
    }

    public java.math.BigDecimal requiredQuantity(Long projectItemId) {
        return repository.requiredQuantity(projectItemId);
    }

    public java.time.Instant lastConfigurationChange(Long projectId) {
        return findByProject(projectId).stream()
                .flatMap(item -> java.util.stream.Stream.concat(java.util.stream.Stream.of(item.getUpdatedAt()),
                        item.getAllocations().stream().map(ProjectItemAllocation::getUpdatedAt)))
                .filter(Objects::nonNull).max(java.time.Instant::compareTo).orElse(null);
    }

    public ProjectItem findByProjectAndId(Long projectId, Long id) {
        return repository.findByIdAndProjectId(id, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция проекта не найдена: " + id));
    }

    @Transactional
    public ProjectItem create(Long projectId, ProjectItem item) {
        item.setId(null);
        item.setProject(projectService.findById(projectId));
        resolveReferences(projectId, item);
        if (item.getCatalogItem().getArchivedAt() != null) {
            throw new IllegalArgumentException("Изделие в архиве. Сначала восстановите его");
        }
        findExisting(projectId, item.getCatalogItem().getId()).ifPresent(existing -> {
            throw new DuplicateProjectItemException(existing.getId());
        });
        return repository.save(item);
    }

    @Transactional
    public ProjectItem update(Long projectId, Long id, ProjectItem values) {
        return update(projectId, id, values, false);
    }

    @Transactional
    public ProjectItem update(Long projectId, Long id, ProjectItem values, boolean mergeConfirmed) {
        jdbc.queryForList("select id from project_items where id=? for update", id);
        ProjectItem item = findByProjectAndId(projectId, id);
        var fixed = jdbc.queryForList("""
                select distinct a.id from project_item_allocations a join transfer_act_items t on t.project_item_allocation_id=a.id
                join transfer_acts h on h.id=t.transfer_act_id where h.transferred and a.project_item_id=?
                """, Long.class, id);
        resolveReferences(projectId, values);
        for (var old : item.getAllocations()) {
            if (!fixed.contains(old.getId())) {
                continue;
            }
            if (!item.getCatalogItem().getId().equals(values.getCatalogItem().getId()) || values.getAllocations().stream()
                    .noneMatch(v -> old.getId().equals(v.getId()) && old.getQuantity().compareTo(v.getQuantity()) == 0
                            && Objects.equals(old.getAppliesFor(), v.getAppliesFor()) && v.getProjectSubsection() != null
                            && old.getProjectSubsection() != null
                            && old.getProjectSubsection().getId().equals(v.getProjectSubsection().getId()))) {
                throw new IllegalArgumentException("Распределение используется в подтверждённом акте");
            }
        }
        if (values.getCatalogItem().getArchivedAt() != null
                && !values.getCatalogItem().getId().equals(item.getCatalogItem().getId())) {
            throw new IllegalArgumentException("Изделие в архиве. Сначала восстановите его");
        }
        if (!item.getCatalogItem().getId().equals(values.getCatalogItem().getId())) {
            validateSameMeasurementUnit(item, values);
        }
        Optional<ProjectItem> duplicate = findExisting(projectId, values.getCatalogItem().getId())
                .filter(existing -> !existing.getId().equals(id));
        if (duplicate.isPresent()) {
            ProjectItem target = duplicate.get();
            validateMergeDependencies(item, target);
            if (!mergeConfirmed) {
                throw new MergeConfirmationRequiredException(target.getId(), target.getCatalogItem().getDesignation());
            }
            applyValues(item, values, false);
            return merge(item, target);
        }
        applyValues(item, values, true);
        return repository.save(item);
    }

    private void applyValues(ProjectItem item, ProjectItem values, boolean replaceCatalogItem) {
        if (replaceCatalogItem) {
            item.setCatalogItem(values.getCatalogItem());
        }
        item.setNotes(values.getNotes());
        Map<Long, ProjectItemAllocation> existing = new HashMap<>();
        item.getAllocations().forEach(allocation -> existing.put(allocation.getId(), allocation));
        Set<Long> retained = new HashSet<>();
        for (ProjectItemAllocation source : values.getAllocations()) {
            if (source.getId() == null) {
                source.setProjectItem(item);
                item.getAllocations().add(source);
            } else {
                ProjectItemAllocation target = existing.get(source.getId());
                if (target == null) {
                    throw new IllegalArgumentException("Распределение не принадлежит позиции проекта");
                }
                target.setProjectAssembly(source.getProjectAssembly());
                target.setProjectSubsection(source.getProjectSubsection());
                target.setAppliesFor(source.getAppliesFor());
                target.setQuantity(source.getQuantity());
                target.setNotes(source.getNotes());
                retained.add(target.getId());
            }
        }
        item.getAllocations().removeIf(allocation -> allocation.getId() != null && !retained.contains(allocation.getId()));
    }

    private void validateSameMeasurementUnit(ProjectItem source, ProjectItem target) {
        Long sourceUnitId = source.getCatalogItem().getMeasurementUnit().getId();
        Long targetUnitId = target.getCatalogItem().getMeasurementUnit().getId();
        if (!Objects.equals(sourceUnitId, targetUnitId)) {
            throw new IllegalArgumentException("Нельзя изменить обозначение: у изделий разные единицы измерения — "
                    + source.getCatalogItem().getUnit() + " и " + target.getCatalogItem().getUnit());
        }
    }

    private void validateMergeDependencies(ProjectItem source, ProjectItem target) {
        Set<Long> targetProcurements = procurementLines.findByProjectItemId(target.getId()).stream()
                .map(line -> line.getProcurement().getId()).collect(java.util.stream.Collectors.toSet());
        Optional<ProcurementLine> collision = procurementLines.findByProjectItemId(source.getId()).stream()
                .filter(line -> targetProcurements.contains(line.getProcurement().getId())).findFirst();
        if (collision.isPresent()) {
            throw new IllegalArgumentException("Нельзя объединить позиции: обе позиции уже добавлены в закупку «"
                    + collision.get().getProcurement().getDisplayNumber() + "»");
        }
    }

    @Transactional
    public void moveCatalogReferences(Long sourceCatalogId, Long targetCatalogId) {
        var sourceItems = repository.findByCatalogItemId(sourceCatalogId);
        var targets = repository.findByCatalogItemId(targetCatalogId).stream()
                .collect(java.util.stream.Collectors.toMap(item -> item.getProject().getId(), item -> item));
        for (ProjectItem source : sourceItems) {
            var target = Optional.ofNullable(targets.get(source.getProject().getId()));
            if (target.isPresent()) {
                validateSameMeasurementUnit(source, target.get());
                validateMergeDependencies(source, target.get());
                merge(source, target.get());
            } else {
                source.setCatalogItem(catalogItemService.findById(targetCatalogId));
            }
        }
        repository.flush();
    }

    private ProjectItem merge(ProjectItem source, ProjectItem target) {
        Map<AllocationKey, ProjectItemAllocation> targetAllocations = new HashMap<>();
        target.getAllocations().forEach(allocation -> targetAllocations.put(allocationKey(allocation), allocation));
        Map<Long, ProjectItemAllocation> allocationReplacements = new HashMap<>();
        for (ProjectItemAllocation sourceAllocation : source.getAllocations()) {
            AllocationKey key = allocationKey(sourceAllocation);
            ProjectItemAllocation targetAllocation = targetAllocations.get(key);
            if (targetAllocation == null) {
                targetAllocation = copyAllocation(sourceAllocation, target);
                target.getAllocations().add(targetAllocation);
                targetAllocations.put(key, targetAllocation);
            } else {
                targetAllocation.setQuantity(targetAllocation.getQuantity().add(sourceAllocation.getQuantity()));
                targetAllocation.setNotes(combineNotes(targetAllocation.getNotes(), sourceAllocation.getNotes()));
            }
            if (sourceAllocation.getId() != null) {
                allocationReplacements.put(sourceAllocation.getId(), targetAllocation);
            }
        }
        target.setNotes(combineNotes(target.getNotes(), source.getNotes()));
        repository.saveAndFlush(target);
        allocationReplacements.forEach((sourceAllocationId, targetAllocation) -> {
            var actItems = transferActItems.findByProjectItemAllocationId(sourceAllocationId);
            actItems.forEach(actItem -> actItem.setProjectItemAllocation(targetAllocation));
            transferActItems.saveAll(actItems);
        });
        List<ProcurementLine> sourceProcurementLines = procurementLines.findByProjectItemId(source.getId());
        sourceProcurementLines.forEach(line -> line.setProjectItem(target));
        procurementLines.saveAll(sourceProcurementLines);
        List<MaterialTransferItem> sourceTransferItems = materialTransferItems.findByProjectItemId(source.getId());
        sourceTransferItems.forEach(line -> line.setProjectItem(target));
        materialTransferItems.saveAll(sourceTransferItems);
        transferActItems.flush();
        procurementLines.flush();
        materialTransferItems.flush();
        repository.delete(source);
        repository.flush();
        return target;
    }

    private ProjectItemAllocation copyAllocation(ProjectItemAllocation source, ProjectItem target) {
        ProjectItemAllocation copy = new ProjectItemAllocation();
        copy.setProjectItem(target);
        copy.setProjectAssembly(source.getProjectAssembly());
        copy.setProjectSubsection(source.getProjectSubsection());
        copy.setAppliesFor(source.getAppliesFor());
        copy.setQuantity(source.getQuantity());
        copy.setNotes(source.getNotes());
        return copy;
    }

    private AllocationKey allocationKey(ProjectItemAllocation allocation) {
        Long assemblyId = allocation.getProjectAssembly() == null ? null : allocation.getProjectAssembly().getId();
        Long subsectionId = allocation.getProjectSubsection() == null ? null : allocation.getProjectSubsection().getId();
        return new AllocationKey(assemblyId, subsectionId, trimToNull(allocation.getAppliesFor()));
    }

    private String combineNotes(String first, String second) {
        String normalizedFirst = trimToNull(first);
        String normalizedSecond = trimToNull(second);
        if (normalizedFirst == null) {
            return normalizedSecond;
        }
        if (normalizedSecond == null || normalizedFirst.equals(normalizedSecond)) {
            return normalizedFirst;
        }
        return normalizedFirst + System.lineSeparator() + normalizedSecond;
    }

    @Transactional
    public java.math.BigDecimal delete(Long projectId, Long id) {
        jdbc.queryForList("select id from project_items where id=? for update", id);
        ProjectItem item = findByProjectAndId(projectId, id);
        if (transferActItems.existsByProjectItemId(id)) {
            throw new IllegalStateException("Позицию нельзя удалить: она уже используется в акте приема-передачи");
        }
        java.math.BigDecimal required = item.getRequiredQuantity();
        java.math.BigDecimal planned = procurementLines.requestedByProjectItem(id);
        if (planned.signum() == 0) {
            repository.delete(item);
            return required;
        }
        if (planned.compareTo(required) >= 0) {
            throw new IllegalStateException("Позицию нельзя удалить: все количество уже включено в закупки");
        }
        java.math.BigDecimal toRemove = required.subtract(planned);
        java.math.BigDecimal remaining = toRemove;
        List<ProjectItemAllocation> allocations = new ArrayList<>(item.getAllocations());
        Collections.reverse(allocations);
        for (ProjectItemAllocation allocation : allocations) {
            if (remaining.signum() == 0) {
                break;
            }
            java.math.BigDecimal removable = allocation.getQuantity().min(remaining);
            allocation.setQuantity(allocation.getQuantity().subtract(removable));
            remaining = remaining.subtract(removable);
        }
        item.getAllocations().removeIf(allocation -> allocation.getQuantity().signum() == 0);
        repository.save(item);
        return toRemove;
    }

    @Transactional
    public int deleteSelected(Long projectId, List<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для удаления");
        }
        var selected = new java.util.LinkedHashSet<>(itemIds);
        for (Long id : selected) {
            delete(projectId, id);
        }
        return selected.size();
    }

    private void resolveReferences(Long projectId, ProjectItem item) {
        if (item.getCatalogItem() == null || item.getCatalogItem().getId() == null) {
            throw new IllegalArgumentException("Выберите изделие");
        }
        item.setCatalogItem(catalogItemService.findById(item.getCatalogItem().getId()));
        if (item.getAllocations() == null || item.getAllocations().isEmpty()) {
            throw new IllegalArgumentException("Добавьте хотя бы одно распределение");
        }
        for (ProjectItemAllocation allocation : item.getAllocations()) {
            if (allocation.getQuantity() == null || allocation.getQuantity().signum() <= 0) {
                throw new IllegalArgumentException("Количество распределения должно быть положительным");
            }
            if (allocation.getProjectAssembly() != null && allocation.getProjectAssembly().getId() != null) {
                allocation.setProjectAssembly(assemblyService.findByProjectAndId(projectId, allocation.getProjectAssembly().getId()));
            } else {
                allocation.setProjectAssembly(null);
            }
            if (allocation.isDetailForTransfer()) {
                if (allocation.getProjectAssembly() == null) {
                    throw new IllegalArgumentException("Для подраздела необходимо выбрать раздел");
                }
                if (allocation.getProjectSubsection() != null && allocation.getProjectSubsection().getId() != null) {
                    allocation.setProjectSubsection(
                            subsectionService.findForAssembly(allocation.getProjectSubsection().getId(), allocation.getProjectAssembly()));
                } else {
                    allocation.setProjectSubsection(
                            subsectionService.resolve(allocation.getProjectAssembly(), allocation.getSubsectionDesignation()));
                }
                allocation.setAppliesFor(trimToNull(allocation.getSubsectionAppliesFor()));
            } else {
                allocation.setProjectSubsection(null);
                allocation.setAppliesFor(null);
            }
            allocation.setProjectItem(item);
            if (!MeasurementUnit.matchesStep(allocation.getQuantity(), item.getCatalogItem().getQuantityStep())) {
                throw new IllegalArgumentException("Количество должно соответствовать шагу единицы измерения: "
                        + item.getCatalogItem().getQuantityStep().stripTrailingZeros().toPlainString());
            }
        }
        Set<String> allocationKeys = new HashSet<>();
        for (ProjectItemAllocation allocation : item.getAllocations()) {
            Long assemblyId = allocation.getProjectAssembly() == null ? null : allocation.getProjectAssembly().getId();
            Long subsectionId = allocation.getProjectSubsection() == null ? null : allocation.getProjectSubsection().getId();
            String key = assemblyId == null
                    ? "without-section"
                    : assemblyId + ":"
                            + (subsectionId == null
                                    ? "without-subsection"
                                    : subsectionId + ":" + Objects.toString(allocation.getAppliesFor(), ""));
            if (!allocationKeys.add(key)) {
                throw new IllegalArgumentException(subsectionId == null
                        ? "Обычная строка раздела может встречаться только один раз"
                        : "Комбинация подраздела и назначения уже указана");
            }
        }
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void initializeSuppliers(Collection<ProjectItem> items) {
        catalogItemService.initializeSuppliers(items.stream().map(item -> item.getCatalogItem().getId()).distinct().toList());
    }

    private String assemblyNames(ProjectItem item) {
        return item.getAllocations().stream().map(ProjectItemAllocation::getProjectAssembly).filter(Objects::nonNull)
                .map(ProjectAssembly::getName).sorted().reduce((a, b) -> a + ", " + b).orElse("");
    }

    public static class DuplicateProjectItemException extends IllegalArgumentException {

        private final Long existingId;

        public DuplicateProjectItemException(Long existingId) {
            super("Это изделие уже добавлено в комплектацию");
            this.existingId = existingId;
        }

        public Long getExistingId() {
            return existingId;
        }
    }

    public static class MergeConfirmationRequiredException extends IllegalArgumentException {

        private final Long existingId;

        public MergeConfirmationRequiredException(Long existingId, String designation) {
            super("Позиция «" + Objects.toString(designation, "без обозначения")
                    + "» уже есть в комплектации. После подтверждения количества будут объединены");
            this.existingId = existingId;
        }

        public Long getExistingId() {
            return existingId;
        }
    }

    private record AllocationKey(Long assemblyId, Long subsectionId, String appliesFor) {
    }
}
