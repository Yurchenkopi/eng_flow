package ru.yurch.engflow.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "laser_cutting_orders")
public class LaserCuttingOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id", nullable = false)
    private Project project;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "contract_line_id")
    private ContractLine contractLine;

    @jakarta.persistence.Transient
    private Long contractLineId;

    public Long getContractLineId() {
        return contractLine == null ? contractLineId : contractLine.getId();
    }

    public void setContractLineId(Long id) {
        contractLineId = id;
    }

    public ContractLine getContractLine() {
        return contractLine;
    }

    public void assignContract(ContractLine line) {
        if (contractLine != null && !contractLine.getId().equals(line.getId())) {
            throw new IllegalStateException("Договор уже задан");
        }
        contractLine = line;
    }

    public String getContractLabel() {
        return contractLine == null ? "Предварительная закупка" : "Договор № " + contractLine.getContract().getNumber();
    }

    @NotNull(message = "Выберите изготовителя")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "manufacturer_organization_id", nullable = false)
    private Organization manufacturerOrganization;
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private LaserCuttingStatus status = LaserCuttingStatus.DRAFT;
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @OneToMany(mappedBy = "laserCuttingOrder", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<@Valid LaserCuttingItem> items = new ArrayList<>();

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

    public Project getProject() {
        return project;
    }

    public void setProject(Project value) {
        project = value;
    }

    public Organization getManufacturerOrganization() {
        return manufacturerOrganization;
    }

    public void setManufacturerOrganization(Organization value) {
        manufacturerOrganization = value;
    }

    public LaserCuttingStatus getStatus() {
        return status;
    }

    public void setStatus(LaserCuttingStatus value) {
        status = value;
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

    public List<LaserCuttingItem> getItems() {
        return items;
    }

    public void setItems(List<LaserCuttingItem> value) {
        items = value == null ? new ArrayList<>() : value;
    }
}
