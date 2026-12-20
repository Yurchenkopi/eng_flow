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
@Table(name = "material_transfers")
public class MaterialTransfer {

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

    @NotNull(message = "Выберите организацию-получателя")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "recipient_organization_id", nullable = false)
    private Organization recipientOrganization;
    @NotNull(message = "Укажите дату передачи")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "transfer_date", nullable = false)
    private LocalDate transferDate = LocalDate.now();
    @Column(columnDefinition = "text")
    private String notes;
    @Column(name = "export_storage_key")
    private String exportStorageKey;
    @Column(name = "export_file_name")
    private String exportFileName;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @OneToMany(mappedBy = "materialTransfer", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<@Valid MaterialTransferItem> items = new ArrayList<>();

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

    public Organization getRecipientOrganization() {
        return recipientOrganization;
    }

    public void setRecipientOrganization(Organization value) {
        recipientOrganization = value;
    }

    public LocalDate getTransferDate() {
        return transferDate;
    }

    public void setTransferDate(LocalDate value) {
        transferDate = value;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String value) {
        notes = value;
    }

    public String getExportStorageKey() {
        return exportStorageKey;
    }

    public void setExportStorageKey(String value) {
        exportStorageKey = value;
    }

    public String getExportFileName() {
        return exportFileName;
    }

    public void setExportFileName(String value) {
        exportFileName = value;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public List<MaterialTransferItem> getItems() {
        return items;
    }

    public void setItems(List<MaterialTransferItem> value) {
        items = value == null ? new ArrayList<>() : value;
    }
}
