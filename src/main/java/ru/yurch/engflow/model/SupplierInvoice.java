package ru.yurch.engflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;

@Entity
@Table(name = "supplier_invoices")
public class SupplierInvoice {

    private Long createdById;
    private LocalDate paidDate;
    private Instant paymentConfirmedAt;
    private Long paymentConfirmedById;
    private String paymentConfirmedByName;

    public LocalDate getPaidDate() {
        return paidDate;
    }

    public Instant getPaymentConfirmedAt() {
        return paymentConfirmedAt;
    }

    public Long getPaymentConfirmedById() {
        return paymentConfirmedById;
    }

    public String getPaymentConfirmedByName() {
        return paymentConfirmedByName;
    }

    public LocalDate deliveryBaseDate() {
        return paidDate == null ? paymentSubmittedDate : paidDate;
    }

    public String getPaymentStatus() {
        return paidDate != null ? "Оплачен" : paymentSubmittedDate == null ? "Не передан на оплату" : "Передан на оплату";
    }

    public void confirmPayment(LocalDate date, long userId, String name) {
        if (paidDate != null || paymentSubmittedDate == null) {
            throw new IllegalStateException("Подтвердить можно только переданный и ещё не оплаченный счёт");
        }
        if (date == null || date.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Укажите дату оплаты не позднее сегодняшней");
        }
        paidDate = date;
        paymentConfirmedById = userId;
        paymentConfirmedByName = name;
        paymentConfirmedAt = Instant.now();
    }

    public Long getCreatedById() {
        return createdById;
    }

    public void setCreatedById(Long value) {
        createdById = value;
    }

    private Long paymentSubmittedById;

    public Long getPaymentSubmittedById() {
        return paymentSubmittedById;
    }

    public void setPaymentSubmittedById(Long value) {
        paymentSubmittedById = value;
    }

    private String paymentSubmittedByName;

    public String getPaymentSubmittedByName() {
        return paymentSubmittedByName;
    }

    public void setPaymentSubmittedByName(String value) {
        paymentSubmittedByName = value;
    }

    private java.time.Instant paymentSubmittedAt;

    public java.time.Instant getPaymentSubmittedAt() {
        return paymentSubmittedAt;
    }

    public void setPaymentSubmittedAt(java.time.Instant value) {
        paymentSubmittedAt = value;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_id", nullable = false)
    private Organization supplier;
    @NotBlank
    @Column(name = "invoice_number", nullable = false)
    private String invoiceNumber;
    @NotNull
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "invoice_date", nullable = false)
    private LocalDate invoiceDate;
    @NotBlank
    @Size(min = 3, max = 3)
    @Column(name = "currency_code", nullable = false, length = 3)
    private String currencyCode = "RUB";
    @Column(name = "exchange_rate", precision = 20, scale = 8)
    private BigDecimal exchangeRate;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "exchange_rate_date")
    private LocalDate exchangeRateDate;
    @jakarta.persistence.Transient
    private boolean exchangeRateSpecified;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "payment_submitted_date")
    private LocalDate paymentSubmittedDate;
    @Column(name = "file_original_name")
    private String fileOriginalName;
    @Column(name = "file_storage_name")
    private String fileStorageName;
    @Column(name = "file_content_type")
    private String fileContentType;
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public Organization getSupplier() {
        return supplier;
    }

    public void setSupplier(Organization value) {
        supplier = value;
    }

    public String getInvoiceNumber() {
        return invoiceNumber;
    }

    public void setInvoiceNumber(String value) {
        invoiceNumber = value;
    }

    public LocalDate getInvoiceDate() {
        return invoiceDate;
    }

    public void setInvoiceDate(LocalDate value) {
        invoiceDate = value;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public void setCurrencyCode(String value) {
        currencyCode = value;
    }

    public BigDecimal getExchangeRate() {
        return exchangeRate;
    }

    public void setExchangeRate(BigDecimal value) {
        exchangeRate = value;
        exchangeRateSpecified = true;
    }

    public LocalDate getExchangeRateDate() {
        return exchangeRateDate;
    }

    public void setExchangeRateDate(LocalDate value) {
        exchangeRateDate = value;
        exchangeRateSpecified = true;
    }

    /**
     * Header updates from older clients without rate fields must not erase a
     * historical rate.
     */
    public boolean exchangeRateSpecified() {
        return exchangeRateSpecified;
    }

    public LocalDate getPaymentSubmittedDate() {
        return paymentSubmittedDate;
    }

    public void setPaymentSubmittedDate(LocalDate value) {
        paymentSubmittedDate = value;
    }

    public String getFileOriginalName() {
        return fileOriginalName;
    }

    public void setFileOriginalName(String value) {
        fileOriginalName = value;
    }

    public String getFileStorageName() {
        return fileStorageName;
    }

    public void setFileStorageName(String value) {
        fileStorageName = value;
    }

    public String getFileContentType() {
        return fileContentType;
    }

    public void setFileContentType(String value) {
        fileContentType = value;
    }

    public boolean hasFile() {
        return fileStorageName != null && !fileStorageName.isBlank();
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String value) {
        notes = value;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
