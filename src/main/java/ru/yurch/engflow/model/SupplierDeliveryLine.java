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
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

@Entity
@Table(
        name = "supplier_delivery_lines",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_delivery_lines_delivery_procurement_line",
                columnNames = {"supplier_delivery_id", "procurement_line_id"}))
public class SupplierDeliveryLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_delivery_id", nullable = false)
    private SupplierDelivery delivery;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "procurement_line_id", nullable = false)
    private ProcurementLine procurementLine;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_invoice_line_id", nullable = false)
    private SupplierInvoiceLine supplierInvoiceLine;

    public SupplierInvoiceLine getSupplierInvoiceLine() {
        return supplierInvoiceLine;
    }

    public void setSupplierInvoiceLine(SupplierInvoiceLine value) {
        supplierInvoiceLine = value;
    }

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

    public SupplierDelivery getDelivery() {
        return delivery;
    }

    public void setDelivery(SupplierDelivery value) {
        delivery = value;
    }

    public ProcurementLine getProcurementLine() {
        return procurementLine;
    }

    public void setProcurementLine(ProcurementLine value) {
        procurementLine = value;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal value) {
        quantity = value;
    }
}
