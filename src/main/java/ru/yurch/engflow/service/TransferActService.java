package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.LaserCuttingItem;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;
import ru.yurch.engflow.model.TransferActNumberSequence;
import ru.yurch.engflow.repository.ProjectItemAllocationRepository;
import ru.yurch.engflow.repository.TransferActItemRepository;
import ru.yurch.engflow.repository.TransferActNumberSequenceRepository;
import ru.yurch.engflow.repository.TransferActRepository;

@Service
@Transactional(readOnly = true)
public class TransferActService {

    private final ProductionBalance production;
    private final TransferActRepository acts;
    private final TransferActItemRepository items;
    private final TransferActNumberSequenceRepository sequences;
    private final ProjectService projects;
    private final ProjectItemAllocationRepository allocations;
    private final ru.yurch.engflow.repository.LaserCuttingItemRepository laserItems;
    private final LaserCuttingService laserCutting;
    private final OrganizationService organizations;

    private final ContractDemandService demand;

    public TransferActService(
            ContractDemandService demand,
            ProductionBalance production,
            TransferActRepository acts,
            TransferActItemRepository items,
            TransferActNumberSequenceRepository sequences,
            ProjectService projects,
            ProjectItemAllocationRepository allocations,
            ru.yurch.engflow.repository.LaserCuttingItemRepository laserItems,
            LaserCuttingService laserCutting,
            OrganizationService organizations) {
        this.demand = demand;
        this.production = production;
        this.acts = acts;
        this.items = items;
        this.sequences = sequences;
        this.projects = projects;
        this.allocations = allocations;
        this.laserItems = laserItems;
        this.laserCutting = laserCutting;
        this.organizations = organizations;
    }

    public List<TransferAct> findAll() {
        return acts.findAllByOrderByYearDescNumberDesc();
    }

    public List<TransferAct> findByContractLines(java.util.Set<Long> ids) {
        return ids.isEmpty() ? List.of() : acts.findByContractLine_IdInOrderByActDateDescIdDesc(ids);
    }

    public List<TransferAct> findByProject(Long projectId) {
        projects.findById(projectId);
        return acts.findByProjectIdOrderByYearDescNumberDesc(projectId);
    }

    public List<TransferAct> findDraftsByProject(Long projectId) {
        return findByProject(projectId).stream().filter(act -> !act.isTransferred()).toList();
    }

    public TransferAct findById(Long id) {
        TransferAct act = acts.findById(id).orElseThrow(() -> new IllegalArgumentException("Акт не найден: " + id));
        calculateTotals(act);
        return act;
    }

    public TransferAct prepare(Long projectId, List<Long> allocationIds) {
        return prepare(projectId, allocationIds, List.of());
    }

    public TransferAct prepare(Long projectId, List<Long> allocationIds, List<Long> laserItemIds) {
        return prepare(projectId, allocationIds, laserItemIds, null);
    }

    public TransferAct prepare(Long projectId, List<Long> allocationIds, List<Long> laserItemIds, Long context) {
        TransferAct act = new TransferAct();
        act.assignContract(demand.require(projectId, context));
        act.setActDate(java.time.LocalDate.now());
        act.setProject(projects.findById(projectId));
        ru.yurch.engflow.model.Organization defaultManufacturer = organizations.findDefaultTransferActManufacturer();
        act.setManufacturerOrganization(defaultManufacturer == null ? new ru.yurch.engflow.model.Organization() : defaultManufacturer);
        if (allocationIds == null) {
            allocationIds = List.of();
        }
        for (Long id : new LinkedHashSet<>(allocationIds)) {
            ProjectItemAllocation allocation = findAllocation(projectId, id);
            if (allocation.getProjectSubsection() == null) {
                throw new IllegalArgumentException("Для передачи в цех необходимо указать подраздел");
            }
            BigDecimal remaining = remaining(allocation, act);
            if (remaining.signum() <= 0) {
                throw new IllegalArgumentException(
                        "Все требуемое количество для «" + allocation.getProjectItem().getCatalogItem().getName() + "» уже передано в цех");
            }
            TransferActItem line = new TransferActItem();
            line.setProjectItemAllocation(allocation);
            line.setQuantity(remaining);
            line.setDestinationDesignation(allocation.getProjectSubsection().getDesignation());
            line.setAppliesFor(allocation.getAppliesFor());
            act.getItems().add(line);
        }
        if (laserItemIds != null) {
            for (Long id : new LinkedHashSet<>(laserItemIds)) {
                LaserCuttingItem source = findLaserItem(projectId, id);
                BigDecimal remaining = laserCutting.remaining(source);
                if (remaining.signum() <= 0) {
                    throw new IllegalArgumentException("Позиция «" + source.getName() + "» уже полностью передана");
                }
                TransferActItem line = new TransferActItem();
                line.setLaserCuttingItem(source);
                line.setQuantity(remaining);
                act.getItems().add(line);
            }
        }
        if (act.getItems().isEmpty()) {
            throw new IllegalArgumentException("Выберите хотя бы одну позицию для создания акта");
        }
        return act;
    }

    @Transactional
    public synchronized TransferAct create(TransferAct act) {
        Project project = requireProject(act, false);
        act.setId(null);
        act.setProject(project);
        act.assignContract(demand.require(project.getId(), act.getContractLineId()));
        act.setManufacturerOrganization(organizations.selectable(requireManufacturer(act).getId(), null));
        act.setTransferred(false);
        int year = act.getActDate().getYear();
        act.setYear(year);
        act.setNumber(nextNumber(year));
        attachAndValidate(act, project);
        return acts.save(act);
    }

    @Transactional
    public TransferAct update(Long id, TransferAct input) {
        TransferAct act = findById(id);
        requireDraft(act);
        Project project = requireProject(input, true);
        if (input.getActDate() == null || input.getActDate().getYear() != act.getYear()) {
            throw new IllegalArgumentException("Год даты акта нельзя изменить после присвоения номера");
        }
        act.setActDate(input.getActDate());
        act.setDeliveredDate(input.getDeliveredDate());
        act.setReceivedDate(input.getReceivedDate());
        act.setDeliveredBy(input.getDeliveredBy());
        act.setReceivedBy(input.getReceivedBy());
        act.setNotes(input.getNotes());
        act.setManufacturerOrganization(organizations.selectable(requireManufacturer(input).getId(), act.getManufacturerOrganization()));
        Map<Long, TransferActItem> existingById = act.getItems().stream()
                .filter(line -> line.getId() != null)
                .collect(Collectors.toMap(TransferActItem::getId, line -> line));
        Set<Long> retainedIds = new HashSet<>();
        List<TransferActItem> additions = new java.util.ArrayList<>();
        for (TransferActItem source : input.getItems()) {
            TransferActItem line = existingLine(source, act.getItems(), existingById, retainedIds);
            if (line.getId() == null) {
                additions.add(line);
            } else {
                retainedIds.add(line.getId());
            }
            line.setProjectItemAllocation(source.getProjectItemAllocation());
            line.setLaserCuttingItem(source.getLaserCuttingItem());
            line.setQuantity(source.getQuantity());
            line.setDestinationDesignation(source.getDestinationDesignation());
            line.setAppliesFor(source.getAppliesFor());
            line.setShopNumber(source.getShopNumber());
            line.setNotes(source.getNotes());
        }
        act.getItems().removeIf(line -> line.getId() != null && !retainedIds.contains(line.getId()));
        act.getItems().addAll(additions);
        attachAndValidate(act, project);
        return acts.save(act);
    }

    @Transactional
    public void finalizeAct(Long id) {
        jdbc.queryForList("select id from transfer_acts where id=? for update", id);
        jdbc.queryForList("""
                select id from contract_lines where id=(select contract_line_id from transfer_acts where id=?) for update
                """, id);
        jdbc.queryForList("""
                select id from project_items where id in (select a.project_item_id from project_item_allocations a
                join transfer_act_items t on t.project_item_allocation_id=a.id where t.transfer_act_id=?) order by id for update
                """, id);
        TransferAct act = findById(id);
        requireDraft(act);
        if (act.getItems().isEmpty()) {
            throw new IllegalArgumentException("Пустой акт нельзя отметить как переданный");
        }
        attachAndValidate(act, act.getProject());
        Map<Long, BigDecimal> quantities = new java.util.TreeMap<>();
        act.getItems().stream().filter(row -> row.getProjectItemAllocation() != null).forEach(
                row -> quantities.merge(row.getProjectItemAllocation().getProjectItem().getId(), row.getQuantity(), BigDecimal::add));
        production.check(act.getContractLineId(), quantities);
        act.setTransferred(true);
    }

    @Transactional
    public void reopen(Long id) {
        TransferAct act = findById(id);
        if (!act.isTransferred()) {
            throw new IllegalStateException("Акт уже находится в черновиках");
        }
        act.setTransferred(false);
    }

    @Transactional
    public void delete(Long id) {
        TransferAct act = findById(id);
        acts.delete(act);
    }

    @Transactional
    public void deleteSelected(Long projectId, List<Long> actIds) {
        if (actIds == null || actIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите акты для удаления");
        }
        for (Long id : new LinkedHashSet<>(actIds)) {
            TransferAct act = findById(id);
            if (!act.getProject().getId().equals(projectId)) {
                throw new IllegalArgumentException("Акт не принадлежит текущему проекту");
            }
            acts.delete(act);
        }
    }

    @Transactional
    public void removeItem(Long actId, Long itemId) {
        TransferAct act = findById(actId);
        requireDraft(act);
        if (!act.getItems().removeIf(line -> Objects.equals(line.getId(), itemId))) {
            throw new IllegalArgumentException("Позиция акта не найдена: " + itemId);
        }
    }

    @Transactional
    public void removeItems(Long actId, List<Long> itemIds) {
        TransferAct act = findById(actId);
        requireDraft(act);
        if (itemIds == null || itemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции акта для удаления");
        }
        Set<Long> selected = new LinkedHashSet<>(itemIds);
        Set<Long> existing = act.getItems().stream().map(TransferActItem::getId).collect(Collectors.toSet());
        if (!existing.containsAll(selected)) {
            throw new IllegalArgumentException("Одна из выбранных позиций не принадлежит акту");
        }
        act.getItems().removeIf(line -> selected.contains(line.getId()));
    }

    @Transactional
    public void addLaserItem(Long actId, Long laserItemId, BigDecimal quantity) {
        TransferAct act = findById(actId);
        requireDraft(act);
        LaserCuttingItem source = findLaserItem(act.getProject().getId(), laserItemId);
        mergeLaserItem(act, source, quantity);
        attachAndValidate(act, act.getProject());
        acts.saveAndFlush(act);
    }

    @Transactional
    public void addConfigurationItem(Long actId, Long allocationId, BigDecimal quantity) {
        TransferAct act = findById(actId);
        requireDraft(act);
        ProjectItemAllocation source = findAllocation(act.getProject().getId(), allocationId);
        mergeConfigurationItem(act, source, quantity);
        attachAndValidate(act, act.getProject());
        acts.saveAndFlush(act);
    }

    @Transactional
    public void addConfigurationItems(Long actId, Long projectId, List<Long> allocationIds) {
        TransferAct act = requireDraftForProject(actId, projectId);
        if (allocationIds == null || allocationIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции комплектации");
        }
        for (Long allocationId : new LinkedHashSet<>(allocationIds)) {
            ProjectItemAllocation source = findAllocation(projectId, allocationId);
            BigDecimal current = act.getItems().stream()
                    .filter(line -> line.getProjectItemAllocation() != null)
                    .filter(line -> Objects.equals(line.getProjectItemAllocation().getId(), source.getId()))
                    .map(TransferActItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal quantity = remaining(source, act).subtract(current).max(BigDecimal.ZERO);
            if (quantity.signum() <= 0) {
                throw new IllegalArgumentException("Позиция «" + source.getProjectItem().getCatalogItem().getName()
                        + "» уже полностью включена в акт");
            }
            mergeConfigurationItem(act, source, quantity);
        }
        attachAndValidate(act, act.getProject());
        acts.saveAndFlush(act);
    }

    @Transactional
    public void addLaserItems(Long actId, Long projectId, List<Long> laserItemIds) {
        TransferAct act = requireDraftForProject(actId, projectId);
        if (laserItemIds == null || laserItemIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции лазерной резки");
        }
        for (Long laserItemId : new LinkedHashSet<>(laserItemIds)) {
            LaserCuttingItem source = findLaserItem(projectId, laserItemId);
            BigDecimal current = act.getItems().stream()
                    .filter(line -> line.getLaserCuttingItem() != null)
                    .filter(line -> Objects.equals(line.getLaserCuttingItem().getId(), source.getId()))
                    .map(TransferActItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal quantity = laserCutting.remainingForAct(source, actId).subtract(current).max(BigDecimal.ZERO);
            if (quantity.signum() <= 0) {
                throw new IllegalArgumentException("Позиция «" + source.getName() + "» уже полностью включена в акт");
            }
            mergeLaserItem(act, source, quantity);
        }
        attachAndValidate(act, act.getProject());
        acts.saveAndFlush(act);
    }

    public BigDecimal transferred(Long allocationId) {
        BigDecimal value = items.transferred(allocationId);
        return value == null ? BigDecimal.ZERO : value;
    }

    public Map<Long, BigDecimal> transferredByProject(Long projectId) {
        return items.transferredByProject(projectId).stream().collect(Collectors.toMap(row -> (Long) row[0], row -> (BigDecimal) row[1]));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    public BigDecimal transferred(Long allocation, Long context) {
        return jdbc.queryForObject("""
                select coalesce(sum(t.quantity),0) from transfer_act_items t join transfer_acts a on a.id=t.transfer_act_id
                where t.project_item_allocation_id=? and a.transferred and a.contract_line_id=?
                """, BigDecimal.class, allocation, context);
    }

    public BigDecimal remaining(ProjectItemAllocation allocation, TransferAct act) {
        var line = act.getContractLine() == null
                ? demand.require(act.getProject().getId(), act.getContractLineId())
                : act.getContractLine();
        return ContractDemandService.required(allocation.getQuantity(), line)
                .subtract(transferred(allocation.getId(), line.getId())).max(BigDecimal.ZERO);
    }

    public BigDecimal remaining(ProjectItemAllocation allocation) {
        return allocation.getQuantity().subtract(transferred(allocation.getId())).max(BigDecimal.ZERO);
    }

    public BigDecimal remainingForAct(ProjectItemAllocation allocation, Long actId) {
        TransferAct act = findById(actId);
        BigDecimal current = act.getItems().stream()
                .filter(line -> line.getProjectItemAllocation() != null)
                .filter(line -> Objects.equals(line.getProjectItemAllocation().getId(), allocation.getId()))
                .map(TransferActItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        return remaining(allocation, act).subtract(current).max(BigDecimal.ZERO);
    }

    public BigDecimal remainingLaserForAct(LaserCuttingItem source, Long actId) {
        TransferAct act = findById(actId);
        BigDecimal current = act.getItems().stream()
                .filter(line -> line.getLaserCuttingItem() != null)
                .filter(line -> Objects.equals(line.getLaserCuttingItem().getId(), source.getId()))
                .map(TransferActItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        return laserCutting.remainingForAct(source, actId).subtract(current).max(BigDecimal.ZERO);
    }

    private Project requireProject(TransferAct act, boolean allowEmpty) {
        if (act.getProject() == null || act.getProject().getId() == null) {
            throw new IllegalArgumentException("Не указан проект");
        }
        Project project = projects.findById(act.getProject().getId());
        if (!allowEmpty && (act.getItems() == null || act.getItems().isEmpty())) {
            throw new IllegalArgumentException("Выберите хотя бы одну позицию");
        }
        return project;
    }

    private void attachAndValidate(TransferAct act, Project project) {
        Map<Long, BigDecimal> requested = new HashMap<>();
        Map<Long, BigDecimal> requestedLaser = new HashMap<>();
        act.getItems().forEach(line -> line.setTransferAct(act));
        for (TransferActItem line : act.getItems()) {
            boolean configuration = line.getProjectItemAllocation() != null
                    && line.getProjectItemAllocation().getId() != null;
            boolean laser = line.getLaserCuttingItem() != null && line.getLaserCuttingItem().getId() != null;
            if (configuration == laser) {
                throw new IllegalArgumentException("Для строки акта должен быть выбран ровно один источник");
            }
            if (line.getQuantity() == null || line.getQuantity().signum() <= 0) {
                throw new IllegalArgumentException("Количество должно быть положительным");
            }
            line.setTransferAct(act);
            if (laser) {
                LaserCuttingItem source = findLaserItem(project.getId(), line.getLaserCuttingItem().getId());
                if (!MeasurementUnit.matchesStep(line.getQuantity(), BigDecimal.ONE)) {
                    throw new IllegalArgumentException("Количество лазерной резки должно быть целым числом штук");
                }
                line.setLaserCuttingItem(source);
                line.setProjectItemAllocation(null);
                requestedLaser.merge(source.getId(), line.getQuantity(), BigDecimal::add);
                continue;
            }
            ProjectItemAllocation allocation = findAllocation(project.getId(), line.getProjectItemAllocation().getId());
            if (allocation.getProjectSubsection() == null && line.getId() == null) {
                throw new IllegalArgumentException("Для передачи в цех необходимо указать подраздел");
            }
            if (!MeasurementUnit.matchesStep(line.getQuantity(), allocation.getProjectItem().getCatalogItem().getQuantityStep())) {
                throw new IllegalArgumentException("Количество должно соответствовать шагу единицы измерения");
            }
            line.setProjectItemAllocation(allocation);
            line.setLaserCuttingItem(null);
            requested.merge(allocation.getId(), line.getQuantity(), BigDecimal::add);
        }
        requested.forEach((id, quantity) -> {
            ProjectItemAllocation allocation = findAllocation(project.getId(), id);
            BigDecimal available = remaining(allocation, act);
            if (quantity.compareTo(available) > 0) {
                throw new IllegalArgumentException("Передаваемое количество для «" + allocation.getProjectItem().getCatalogItem().getName()
                        + "» превышает остаток " + available.stripTrailingZeros().toPlainString());
            }
        });
        requestedLaser.forEach((id, quantity) -> {
            LaserCuttingItem source = findLaserItem(project.getId(), id);
            if (!act.getContractLineId().equals(source.getLaserCuttingOrder().getContractLineId())) {
                throw new IllegalArgumentException("Заказ резки относится к другому договору");
            }
            BigDecimal available = laserCutting.remainingForAct(source, act.getId());
            if (quantity.compareTo(available) > 0) {
                throw new IllegalArgumentException("Передаваемое количество для «" + source.getName()
                        + "» превышает остаток " + available.stripTrailingZeros().toPlainString());
            }
        });
    }

    private ProjectItemAllocation findAllocation(Long projectId, Long id) {
        return allocations.findByIdAndProjectItemProjectId(id, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Распределение проекта не найдено: " + id));
    }

    private void mergeConfigurationItem(TransferAct act, ProjectItemAllocation source, BigDecimal quantity) {
        List<TransferActItem> matching = act.getItems().stream()
                .filter(line -> line.getProjectItemAllocation() != null)
                .filter(line -> Objects.equals(line.getProjectItemAllocation().getId(), source.getId()))
                .toList();
        TransferActItem target = matching.isEmpty() ? new TransferActItem() : matching.getFirst();
        BigDecimal total = matching.stream().map(TransferActItem::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add).add(quantity);
        if (matching.isEmpty()) {
            target.setTransferAct(act);
            target.setProjectItemAllocation(source);
            target.setDestinationDesignation(source.getProjectSubsection() == null
                    ? null
                    : source.getProjectSubsection().getDesignation());
            target.setAppliesFor(source.getAppliesFor());
            act.getItems().add(target);
        } else if (matching.size() > 1) {
            act.getItems().removeAll(matching.subList(1, matching.size()));
        }
        target.setQuantity(total);
    }

    private void mergeLaserItem(TransferAct act, LaserCuttingItem source, BigDecimal quantity) {
        List<TransferActItem> matching = act.getItems().stream()
                .filter(line -> line.getLaserCuttingItem() != null)
                .filter(line -> Objects.equals(line.getLaserCuttingItem().getId(), source.getId()))
                .toList();
        TransferActItem target = matching.isEmpty() ? new TransferActItem() : matching.getFirst();
        BigDecimal total = matching.stream().map(TransferActItem::getQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add).add(quantity);
        if (matching.isEmpty()) {
            target.setTransferAct(act);
            target.setLaserCuttingItem(source);
            act.getItems().add(target);
        } else if (matching.size() > 1) {
            act.getItems().removeAll(matching.subList(1, matching.size()));
        }
        target.setQuantity(total);
    }

    private LaserCuttingItem findLaserItem(Long projectId, Long id) {
        return laserItems.findByIdAndLaserCuttingOrderProjectId(id, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция лазерной резки текущего проекта не найдена"));
    }

    private ru.yurch.engflow.model.Organization requireManufacturer(TransferAct act) {
        if (act.getManufacturerOrganization() == null || act.getManufacturerOrganization().getId() == null) {
            throw new IllegalArgumentException("Выберите изготовителя");
        }
        return organizations.findById(act.getManufacturerOrganization().getId());
    }

    private TransferActItem existingLine(
            TransferActItem source,
            List<TransferActItem> current,
            Map<Long, TransferActItem> existingById,
            Set<Long> retainedIds) {
        if (source.getId() != null) {
            TransferActItem existing = existingById.get(source.getId());
            if (existing == null || retainedIds.contains(source.getId())) {
                throw new IllegalArgumentException("Позиция акта не принадлежит редактируемому акту");
            }
            return existing;
        }
        if (source.getProjectItemAllocation() != null && source.getProjectItemAllocation().getId() != null) {
            Long allocationId = source.getProjectItemAllocation().getId();
            return current.stream()
                    .filter(line -> line.getId() != null && !retainedIds.contains(line.getId()))
                    .filter(line -> line.getProjectItemAllocation().getId().equals(allocationId))
                    .findFirst()
                    .orElseGet(TransferActItem::new);
        }
        if (source.getLaserCuttingItem() != null && source.getLaserCuttingItem().getId() != null) {
            Long laserId = source.getLaserCuttingItem().getId();
            return current.stream()
                    .filter(line -> line.getId() != null && !retainedIds.contains(line.getId()))
                    .filter(line -> line.getLaserCuttingItem() != null && line.getLaserCuttingItem().getId().equals(laserId))
                    .findFirst().orElseGet(TransferActItem::new);
        }
        return new TransferActItem();
    }

    private void requireDraft(TransferAct act) {
        if (act.isTransferred()) {
            throw new IllegalStateException("Переданный акт нельзя изменить или удалить");
        }
    }

    private TransferAct requireDraftForProject(Long actId, Long projectId) {
        TransferAct act = findById(actId);
        requireDraft(act);
        if (!act.getProject().getId().equals(projectId)) {
            throw new IllegalArgumentException("Акт не принадлежит текущему проекту");
        }
        return act;
    }

    private int nextNumber(int year) {
        TransferActNumberSequence sequence = sequences.findForUpdate(year).orElseGet(() -> {
            TransferActNumberSequence created = new TransferActNumberSequence();
            created.setYear(year);
            created.setNextNumber(1);
            return sequences.saveAndFlush(created);
        });
        int number = sequence.getNextNumber();
        sequence.setNextNumber(number + 1);
        sequences.save(sequence);
        return number;
    }

    private void calculateTotals(TransferAct act) {
        act.getItems().sort(Comparator.comparing(this::designationKey, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(line -> text(line.getAppliesFor()), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(line -> line.getId() == null ? Long.MAX_VALUE : line.getId()));
        Map<String, BigDecimal> totals = act.getItems().stream()
                .collect(Collectors.groupingBy(this::designationKey, LinkedHashMap::new,
                        Collectors.reducing(BigDecimal.ZERO, TransferActItem::getQuantity, BigDecimal::add)));
        act.getItems().forEach(line -> line.setTotalSameCatalogItem(totals.get(designationKey(line))));
    }

    private String designationKey(TransferActItem line) {
        return text(line.getSourceDesignation()).trim().toLowerCase(java.util.Locale.ROOT);
    }

    private String text(String value) {
        return value == null ? "" : value;
    }
}
