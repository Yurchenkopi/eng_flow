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
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.Valid;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;

@Entity
@Table(
        name = "transfer_acts",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_transfer_acts_year_number",
                columnNames = {
                        "act_year",
                        "number"}))
public class TransferAct {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Integer number;
    @Column(name = "act_year", nullable = false)
    private Integer year;
    @NotNull(message = "Укажите дату акта")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "act_date", nullable = false)
    private LocalDate actDate = LocalDate.now();
    @NotNull(message = "Укажите дату сдачи")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "delivered_date", nullable = false)
    private LocalDate deliveredDate = LocalDate.now();
    @NotNull(message = "Укажите дату принятия")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    @Column(name = "received_date", nullable = false)
    private LocalDate receivedDate = LocalDate.now();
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

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "manufacturer_organization_id")
    private Organization manufacturerOrganization;
    @NotBlank(message = "Укажите, кто сдал")
    @Column(name = "delivered_by", nullable = false)
    private String deliveredBy;
    @NotBlank(message = "Укажите, кто принял")
    @Column(name = "received_by", nullable = false)
    private String receivedBy;
    @Column(columnDefinition = "text")
    private String notes;
    @Column(nullable = false)
    private boolean transferred;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @OneToMany(mappedBy = "transferAct", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<@Valid TransferActItem> items = new ArrayList<>();

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public String getDisplayNumber() {
        return number + "/" + year;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Integer getNumber() {
        return number;
    }

    public void setNumber(Integer number) {
        this.number = number;
    }

    public Integer getYear() {
        return year;
    }

    public void setYear(Integer year) {
        this.year = year;
    }

    public LocalDate getActDate() {
        return actDate;
    }

    public void setActDate(LocalDate actDate) {
        this.actDate = actDate;
    }

    public LocalDate getDeliveredDate() {
        return deliveredDate;
    }

    public void setDeliveredDate(LocalDate deliveredDate) {
        this.deliveredDate = deliveredDate;
    }

    public LocalDate getReceivedDate() {
        return receivedDate;
    }

    public void setReceivedDate(LocalDate receivedDate) {
        this.receivedDate = receivedDate;
    }

    public Project getProject() {
        return project;
    }

    public void setProject(Project project) {
        this.project = project;
    }

    public Organization getManufacturerOrganization() {
        return manufacturerOrganization;
    }

    public void setManufacturerOrganization(Organization value) {
        manufacturerOrganization = value;
    }

    public String getDeliveredBy() {
        return deliveredBy;
    }

    public void setDeliveredBy(String deliveredBy) {
        this.deliveredBy = deliveredBy;
    }

    public String getReceivedBy() {
        return receivedBy;
    }

    public void setReceivedBy(String receivedBy) {
        this.receivedBy = receivedBy;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public boolean isTransferred() {
        return transferred;
    }

    public void setTransferred(boolean transferred) {
        this.transferred = transferred;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public List<TransferActItem> getItems() {
        return items;
    }

    public void setItems(List<TransferActItem> items) {
        this.items = items == null ? new ArrayList<>() : items;
    }
}
