package ru.yurch.engflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(
        name = "supplier_invoice_lines",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_invoice_lines_invoice_procurement_line",
                columnNames = {
                        "supplier_invoice_id",
                        "procurement_line_id"}))
public class SupplierInvoiceLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_invoice_id", nullable = false)
    private SupplierInvoice supplierInvoice;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "procurement_line_id", nullable = false)
    private ProcurementLine procurementLine;
    @NotNull
    @DecimalMin("0.0001")
    @Digits(integer = 15, fraction = 4)
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;
    @DecimalMin("0.00")
    @Digits(integer = 15, fraction = 2)
    @Column(name = "unit_price", precision = 19, scale = 2)
    private BigDecimal unitPrice;
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "delivery_term_type", length = 30)
    @Enumerated(EnumType.STRING)
    private DeliveryTermType deliveryTermType;
    @Column(name = "delivery_term_days")
    private Integer deliveryTermDays;
    @Column(name = "planned_delivery_date")
    private LocalDate plannedDeliveryDate;

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public SupplierInvoice getSupplierInvoice() {
        return supplierInvoice;
    }

    public void setSupplierInvoice(SupplierInvoice value) {
        supplierInvoice = value;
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

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public void setUnitPrice(BigDecimal value) {
        unitPrice = value;
    }

    public BigDecimal getLineTotal() {
        return unitPrice == null ? null : quantity.multiply(unitPrice);
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String value) {
        notes = value;
    }

    public DeliveryTermType getDeliveryTermType() {
        return deliveryTermType;
    }

    public void setDeliveryTermType(DeliveryTermType value) {
        deliveryTermType = value;
    }

    public Integer getDeliveryTermDays() {
        return deliveryTermDays;
    }

    public void setDeliveryTermDays(Integer value) {
        deliveryTermDays = value;
    }

    public LocalDate getPlannedDeliveryDate() {
        return plannedDeliveryDate;
    }

    public void setPlannedDeliveryDate(LocalDate value) {
        plannedDeliveryDate = value;
    }

    public boolean isPreliminary() {
        return plannedDeliveryDate != null && deliveryTermType != DeliveryTermType.FIXED_DATE
                && supplierInvoice != null && supplierInvoice.getPaidDate() == null;
    }

    public String getDeliveryTermDisplay() {
        if (deliveryTermType == null) {
            return "—";
        }
        if (deliveryTermType == DeliveryTermType.FIXED_DATE) {
            return plannedDeliveryDate == null ? "—" : "до " + formatDate(plannedDeliveryDate);
        }
        String unit = deliveryTermType == DeliveryTermType.WORKING_DAYS ? " раб. дн." : " кал. дн.";
        String result = deliveryTermDays + unit;
        return plannedDeliveryDate == null
                ? result
                : result + " → " + formatDate(plannedDeliveryDate) + (isPreliminary() ? " (предв.)" : "");
    }

    private String formatDate(LocalDate value) {
        return value.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
    }
}
