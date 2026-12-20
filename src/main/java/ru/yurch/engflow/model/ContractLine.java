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
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.LocalDate;

@Entity
@Table(name = "contract_lines")
public class ContractLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(nullable = false, name = "contract_id")
    private Contract contract;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(nullable = false, name = "project_id")
    private Project project;

    private int quantity;

    private LocalDate dueDate;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private ContractStatus status;

    private LocalDate completionDate;

    protected ContractLine() {
    }

    public ContractLine(Contract contract, Project project, Integer quantity, LocalDate dueDate) {
        this.contract = contract;
        this.project = project;
        status = ContractStatus.DRAFT;
        revise(quantity, dueDate);
    }

    public void revise(Integer value, LocalDate deadline) {
        if (status != ContractStatus.DRAFT) {
            throw new IllegalArgumentException("Изменить можно только черновую позицию");
        }
        if (value == null || value <= 0 || deadline == null) {
            throw new IllegalArgumentException("Укажите целое положительное количество установок и срок");
        }
        quantity = value;
        dueDate = deadline;
    }

    public void activate() {
        if (status != ContractStatus.DRAFT) {
            throw new IllegalArgumentException("Для запуска нужен черновик");
        }
        status = ContractStatus.ACTIVE;
    }

    public Long getId() {
        return id;
    }

    public Contract getContract() {
        return contract;
    }

    public Project getProject() {
        return project;
    }

    public int getQuantity() {
        return quantity;
    }

    public LocalDate getDueDate() {
        return dueDate;
    }

    public ContractStatus getStatus() {
        return status;
    }

    public LocalDate getCompletionDate() {
        return completionDate;
    }
}
