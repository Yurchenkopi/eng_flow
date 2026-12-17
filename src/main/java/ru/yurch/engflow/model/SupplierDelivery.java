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
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;

@Entity
@Table(name = "supplier_deliveries")
public class SupplierDelivery {

    @jakarta.persistence.Version
    private Long revision;

    public Long getRevision() {
        return revision;
    }

    public void setRevision(Long value) {
        revision = value;
    }

    public void registerAt(Instant value) {
        createdAt = value;
    }

    private Long createdById;

    public Long getCreatedById() {
        return createdById;
    }

    public void setCreatedById(Long value) {
        createdById = value;
    }

    private String createdByName;

    public String getCreatedByName() {
        return createdByName;
    }

    public void setCreatedByName(String value) {
        createdByName = value;
    }

    private Long editedById;

    public Long getEditedById() {
        return editedById;
    }

    public void setEditedById(Long value) {
        editedById = value;
    }

    private String editedByName;

    public String getEditedByName() {
        return editedByName;
    }

    public void setEditedByName(String value) {
        editedByName = value;
    }

    private java.time.Instant editedAt;

    public java.time.Instant getEditedAt() {
        return editedAt;
    }

    public void setEditedAt(java.time.Instant value) {
        editedAt = value;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "procurement_id", nullable = false)
    private Procurement procurement;
    @NotNull
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "received_date", nullable = false)
    private LocalDate receivedDate;
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @OneToMany(mappedBy = "delivery", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<@Valid SupplierDeliveryLine> lines = new ArrayList<>();

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = createdAt == null ? now : createdAt;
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

    public Procurement getProcurement() {
        return procurement;
    }

    public void setProcurement(Procurement value) {
        procurement = value;
    }

    public LocalDate getReceivedDate() {
        return receivedDate;
    }

    public void setReceivedDate(LocalDate value) {
        receivedDate = value;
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

    public List<SupplierDeliveryLine> getLines() {
        return lines;
    }

    public void setLines(List<SupplierDeliveryLine> value) {
        lines = value;
    }
}
