package ru.yurch.engflow.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "material_transfer_items")
public class MaterialTransferItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "material_transfer_id", nullable = false)
    private MaterialTransfer materialTransfer;
    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_item_id", nullable = false)
    private ProjectItem projectItem;
    @NotNull(message = "Укажите количество")
    @DecimalMin(value = "0.0001", message = "Количество должно быть положительным")
    @Digits(integer = 15, fraction = 4)
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;
    @Column(columnDefinition = "text")
    private String notes;
    @OneToMany(mappedBy = "materialTransferItem", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<MaterialTransferInvoiceAllocation> invoiceAllocations = new ArrayList<>();

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public MaterialTransfer getMaterialTransfer() {
        return materialTransfer;
    }

    public void setMaterialTransfer(MaterialTransfer value) {
        materialTransfer = value;
    }

    public ProjectItem getProjectItem() {
        return projectItem;
    }

    public void setProjectItem(ProjectItem value) {
        projectItem = value;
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

    public List<MaterialTransferInvoiceAllocation> getInvoiceAllocations() {
        return invoiceAllocations;
    }

    public void setInvoiceAllocations(List<MaterialTransferInvoiceAllocation> value) {
        invoiceAllocations = value == null ? new ArrayList<>() : value;
    }

    @Transient
    public BigDecimal getUnallocatedQuantity() {
        BigDecimal allocated = invoiceAllocations.stream().map(MaterialTransferInvoiceAllocation::getQuantity)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        return quantity == null ? BigDecimal.ZERO : quantity.subtract(allocated);
    }
}
