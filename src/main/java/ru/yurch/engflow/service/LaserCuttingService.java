package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.LaserCuttingItem;
import ru.yurch.engflow.model.LaserCuttingOrder;
import ru.yurch.engflow.model.LaserCuttingStatus;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.repository.LaserCuttingItemRepository;
import ru.yurch.engflow.repository.LaserCuttingOrderRepository;
import ru.yurch.engflow.repository.TransferActItemRepository;

@Service
@Transactional(readOnly = true)
public class LaserCuttingService {

    private final LaserCuttingOrderRepository orders;
    private final LaserCuttingItemRepository items;
    private final TransferActItemRepository transferItems;
    private final ProjectService projects;
    private final OrganizationService organizations;

    private final ContractDemandService demand;

    public LaserCuttingService(
            ContractDemandService demand,
            LaserCuttingOrderRepository orders,
            LaserCuttingItemRepository items,
            TransferActItemRepository transferItems,
            ProjectService projects,
            OrganizationService organizations) {
        this.demand = demand;
        this.orders = orders;
        this.items = items;
        this.transferItems = transferItems;
        this.projects = projects;
        this.organizations = organizations;
    }

    public List<LaserCuttingOrder> findByContractLines(java.util.Set<Long> ids) {
        return ids.isEmpty() ? List.of() : orders.findByContractLine_IdInOrderByCreatedAtDesc(ids);
    }

    public List<LaserCuttingOrder> findByProject(Long projectId) {
        projects.findById(projectId);
        return orders.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    public LaserCuttingOrder findById(Long id) {
        return orders.findById(id).orElseThrow(() -> new IllegalArgumentException("Заказ лазерной резки не найден: " + id));
    }

    public List<LaserCuttingItem> findItemsByProject(Long projectId) {
        projects.findById(projectId);
        return items.findByLaserCuttingOrderProjectIdOrderByIdAsc(projectId);
    }

    public LaserCuttingItem findItem(Long projectId, Long itemId) {
        return items.findByIdAndLaserCuttingOrderProjectId(itemId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Позиция лазерной резки не найдена"));
    }

    @Transactional
    public LaserCuttingOrder create(LaserCuttingOrder order) {
        order.setId(null);
        order.assignContract(demand.require(order.getProject().getId(), order.getContractLineId()));
        attachAndValidate(order);
        organizations.selectable(order.getManufacturerOrganization().getId(), null);
        return orders.save(order);
    }

    @Transactional
    public LaserCuttingOrder update(Long id, LaserCuttingOrder input) {
        LaserCuttingOrder order = findById(id);
        if (input.getProject() == null || !order.getProject().getId().equals(input.getProject().getId())) {
            throw new IllegalArgumentException("Проект заказа нельзя изменить");
        }
        if (input.getManufacturerOrganization() != null && input.getManufacturerOrganization().getId() != null) {
            organizations.selectable(input.getManufacturerOrganization().getId(), order.getManufacturerOrganization());
        }
        order.setManufacturerOrganization(input.getManufacturerOrganization());
        order.setStatus(input.getStatus());
        order.setNotes(input.getNotes());
        java.util.Map<Long, LaserCuttingItem> existing = order.getItems().stream()
                .filter(item -> item.getId() != null).collect(java.util.stream.Collectors.toMap(LaserCuttingItem::getId, item -> item));
        java.util.Set<Long> retained = new java.util.HashSet<>();
        List<LaserCuttingItem> additions = new java.util.ArrayList<>();
        for (LaserCuttingItem source : input.getItems()) {
            LaserCuttingItem target;
            if (source.getId() == null) {
                target = new LaserCuttingItem();
                additions.add(target);
            } else {
                target = existing.get(source.getId());
                if (target == null || !retained.add(source.getId())) {
                    throw new IllegalArgumentException("Позиция не принадлежит редактируемому заказу");
                }
            }
            target.setDesignation(source.getDesignation());
            target.setName(source.getName());
            target.setQuantity(source.getQuantity());
        }
        for (LaserCuttingItem item : order.getItems()) {
            if (item.getId() != null && !retained.contains(item.getId())
                    && transferItems.existsByLaserCuttingItemId(item.getId())) {
                throw new IllegalArgumentException("Нельзя удалить позицию лазерной резки, включенную в акт");
            }
        }
        order.getItems().removeIf(item -> item.getId() != null && !retained.contains(item.getId()));
        order.getItems().addAll(additions);
        attachAndValidate(order);
        return orders.save(order);
    }

    @Transactional
    public void delete(Long id) {
        LaserCuttingOrder order = findById(id);
        requireDeletable(order);
        orders.delete(order);
    }

    @Transactional
    public void deleteSelected(Long projectId, List<Long> orderIds) {
        projects.findById(projectId);
        if (orderIds == null || orderIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите заказы для удаления");
        }
        List<LaserCuttingOrder> selected = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(orderIds)) {
            LaserCuttingOrder order = findById(id);
            if (!order.getProject().getId().equals(projectId)) {
                throw new IllegalArgumentException("Заказ не принадлежит текущему проекту");
            }
            requireDeletable(order);
            selected.add(order);
        }
        orders.deleteAll(selected);
        orders.flush();
    }

    private void requireDeletable(LaserCuttingOrder order) {
        if (transferItems.existsByLaserCuttingOrderId(order.getId())) {
            throw new IllegalArgumentException("Нельзя удалить заказ: его позиции включены в акт");
        }
    }

    public BigDecimal transferred(Long laserItemId) {
        BigDecimal value = transferItems.transferredLaser(laserItemId);
        return value == null ? BigDecimal.ZERO : value;
    }

    public BigDecimal remaining(LaserCuttingItem item) {
        return item.getQuantity().subtract(transferred(item.getId())).max(BigDecimal.ZERO);
    }

    public BigDecimal remainingForAct(LaserCuttingItem item, Long actId) {
        BigDecimal used = actId == null
                ? transferred(item.getId())
                : transferItems.transferredLaserExcludingAct(item.getId(), actId);
        return item.getQuantity().subtract(used == null ? BigDecimal.ZERO : used).max(BigDecimal.ZERO);
    }

    private void attachAndValidate(LaserCuttingOrder order) {
        if (order.getProject() == null || order.getProject().getId() == null) {
            throw new IllegalArgumentException("Не указан проект");
        }
        Project project = projects.findById(order.getProject().getId());
        if (order.getManufacturerOrganization() == null || order.getManufacturerOrganization().getId() == null) {
            throw new IllegalArgumentException("Выберите изготовителя");
        }
        order.setProject(project);
        order.setManufacturerOrganization(organizations.findById(order.getManufacturerOrganization().getId()));
        if (order.getStatus() == null) {
            order.setStatus(LaserCuttingStatus.DRAFT);
        }
        if (order.getItems() == null || order.getItems().isEmpty()) {
            throw new IllegalArgumentException("Добавьте хотя бы одну позицию");
        }
        for (LaserCuttingItem item : order.getItems()) {
            if (item.getDesignation() == null || item.getDesignation().isBlank()
                    || item.getName() == null || item.getName().isBlank()) {
                throw new IllegalArgumentException("Укажите обозначение и наименование позиции");
            }
            if (item.getQuantity() == null || item.getQuantity().signum() <= 0
                    || !MeasurementUnit.matchesStep(item.getQuantity(), BigDecimal.ONE)) {
                throw new IllegalArgumentException("Количество лазерной резки должно быть целым числом штук");
            }
            if (item.getId() != null && item.getQuantity().compareTo(transferred(item.getId())) < 0) {
                throw new IllegalArgumentException("Количество нельзя уменьшить ниже уже переданного");
            }
            item.setLaserCuttingOrder(order);
        }
    }
}
