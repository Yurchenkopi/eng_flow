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
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

@Entity
@Table(name = "material_transfer_invoice_allocations")
public class MaterialTransferInvoiceAllocation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "material_transfer_item_id", nullable = false)
    private MaterialTransferItem materialTransferItem;
    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_invoice_line_id", nullable = false)
    private SupplierInvoiceLine supplierInvoiceLine;
    @NotNull
    @DecimalMin("0.0001")
    @Digits(integer = 15, fraction = 4)
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public MaterialTransferItem getMaterialTransferItem() {
        return materialTransferItem;
    }

    public void setMaterialTransferItem(MaterialTransferItem value) {
        materialTransferItem = value;
    }

    public SupplierInvoiceLine getSupplierInvoiceLine() {
        return supplierInvoiceLine;
    }

    public void setSupplierInvoiceLine(SupplierInvoiceLine value) {
        supplierInvoiceLine = value;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal value) {
        quantity = value;
    }
}
