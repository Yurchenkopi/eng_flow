package ru.yurch.engflow.model;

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
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

@Entity
@Table(name = "catalog_items")
public class CatalogItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "archived_at")
    private java.time.Instant archivedAt;

    public java.time.Instant getArchivedAt() {
        return archivedAt;
    }

    public void setArchivedAt(java.time.Instant value) {
        archivedAt = value;
    }

    @Size(max = 255)
    private String designation;
    @NotBlank(message = "Укажите наименование изделия")
    @Size(max = 255)
    @Column(nullable = false)
    private String name;
    @Size(max = 255)
    private String manufacturer;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "manufacturer_id")
    private Organization manufacturerOrganization;
    @NotNull(message = "Укажите единицу измерения")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "measurement_unit_id", nullable = false)
    private MeasurementUnit measurementUnit = new MeasurementUnit();
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @OneToMany(mappedBy = "catalogItem")
    @OrderBy("id ASC")
    private Set<ItemSupplier> itemSuppliers = new LinkedHashSet<>();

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

    public void setId(Long id) {
        this.id = id;
    }

    public String getDesignation() {
        return designation;
    }

    public void setDesignation(String designation) {
        this.designation = designation;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getManufacturer() {
        if (manufacturerOrganization == null) {
            return manufacturer;
        }
        String shortName = manufacturerOrganization.getShortName();
        return shortName == null || shortName.isBlank() ? manufacturerOrganization.getName() : shortName;
    }

    public void setManufacturer(String manufacturer) {
        this.manufacturer = manufacturer;
    }

    public Organization getManufacturerOrganization() {
        return manufacturerOrganization;
    }

    public void setManufacturerOrganization(Organization value) {
        manufacturerOrganization = value;
    }

    public MeasurementUnit getMeasurementUnit() {
        return measurementUnit;
    }

    public void setMeasurementUnit(MeasurementUnit value) {
        measurementUnit = value;
    }

    @Transient
    public String getUnit() {
        return measurementUnit == null ? "" : measurementUnit.getName();
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Set<ItemSupplier> getItemSuppliers() {
        return itemSuppliers;
    }

    @Transient
    public java.util.List<String> getSupplierNames() {
        return itemSuppliers.stream().map(ItemSupplier::getSupplier).filter(java.util.Objects::nonNull)
                .map(supplier -> supplier.getShortName() == null || supplier.getShortName().isBlank()
                        ? supplier.getName()
                        : supplier.getShortName())
                .filter(java.util.Objects::nonNull).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    @Transient
    public String getSupplierSummary() {
        var names = getSupplierNames();
        return names.isEmpty() ? "—" : String.join("\n", names);
    }

    @Transient
    public BigDecimal getQuantityStep() {
        return measurementUnit == null ? new BigDecimal("0.0001") : measurementUnit.getQuantityStep();
    }
}
