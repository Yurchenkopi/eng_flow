package ru.yurch.engflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import java.math.BigDecimal;

@Entity
@Table(name = "transfer_act_items")
public class TransferActItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transfer_act_id", nullable = false)
    private TransferAct transferAct;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "project_item_allocation_id")
    private ProjectItemAllocation projectItemAllocation;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "laser_cutting_item_id")
    private LaserCuttingItem laserCuttingItem;
    @Column(name = "destination_designation")
    private String destinationDesignation;
    @Column(name = "applies_for")
    private String appliesFor;
    @Column(name = "shop_number", length = 100)
    private String shopNumber;
    @jakarta.validation.constraints.NotNull(message = "Укажите количество")
    @DecimalMin(value = "0.0001", message = "Количество должно быть положительным")
    @Digits(integer = 15, fraction = 4)
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;
    @Column(columnDefinition = "text")
    private String notes;
    @Transient
    private BigDecimal totalSameCatalogItem;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public TransferAct getTransferAct() {
        return transferAct;
    }

    public void setTransferAct(TransferAct transferAct) {
        this.transferAct = transferAct;
    }

    public ProjectItemAllocation getProjectItemAllocation() {
        return projectItemAllocation;
    }

    public void setProjectItemAllocation(ProjectItemAllocation value) {
        projectItemAllocation = value;
    }

    public LaserCuttingItem getLaserCuttingItem() {
        return laserCuttingItem;
    }

    public void setLaserCuttingItem(LaserCuttingItem value) {
        laserCuttingItem = value;
    }

    public boolean isLaserCuttingSource() {
        return laserCuttingItem != null;
    }

    public String getSourceDesignation() {
        if (laserCuttingItem != null) {
            return laserCuttingItem.getDesignation();
        }
        return projectItemAllocation == null || projectItemAllocation.getProjectItem() == null
                || projectItemAllocation.getProjectItem().getCatalogItem() == null
                        ? null
                        : projectItemAllocation.getProjectItem().getCatalogItem().getDesignation();
    }

    public String getSourceName() {
        if (laserCuttingItem != null) {
            return laserCuttingItem.getName();
        }
        return projectItemAllocation == null || projectItemAllocation.getProjectItem() == null
                || projectItemAllocation.getProjectItem().getCatalogItem() == null
                        ? "Источник не выбран"
                        : projectItemAllocation.getProjectItem().getCatalogItem().getName();
    }

    public String getSourceUnit() {
        if (laserCuttingItem != null) {
            return "шт.";
        }
        return projectItemAllocation == null || projectItemAllocation.getProjectItem() == null
                || projectItemAllocation.getProjectItem().getCatalogItem() == null
                        ? ""
                        : projectItemAllocation.getProjectItem().getCatalogItem().getUnit();
    }

    public String getDestinationDesignation() {
        return destinationDesignation;
    }

    public void setDestinationDesignation(String value) {
        destinationDesignation = value;
    }

    public String getAppliesFor() {
        return appliesFor;
    }

    public void setAppliesFor(String value) {
        appliesFor = value;
    }

    public String getShopNumber() {
        return shopNumber;
    }

    public void setShopNumber(String value) {
        shopNumber = value;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal value) {
        quantity = value;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String value) {
        notes = value;
    }

    public BigDecimal getTotalSameCatalogItem() {
        return totalSameCatalogItem;
    }

    public void setTotalSameCatalogItem(BigDecimal value) {
        totalSameCatalogItem = value;
    }
}
