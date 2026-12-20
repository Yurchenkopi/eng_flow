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
import jakarta.persistence.Version;
import java.time.LocalDate;
import java.time.Instant;

@Entity
@Table(name = "contracts")
public class Contract {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, length = 100)
    private String number;

    private LocalDate contractDate;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(nullable = false, name = "customer_id")
    private Organization customer;
    @Column(columnDefinition = "text")
    private String notes;

    private Instant createdAt;

    private Long createdById;

    private Instant updatedAt;

    private Long updatedById;
    @Version
    private Long revision;

    protected Contract() {
    }

    public Contract(String number, LocalDate date, Organization customer, String notes, Long actor) {
        change(number, date, customer, notes, actor);
        createdAt = updatedAt;
        createdById = actor;
    }

    public void change(String value, LocalDate date, Organization organization, String text, Long actor) {
        if (value == null || value.isBlank() || value.strip().length() > 100 || date == null || organization == null) {
            throw new IllegalArgumentException("Укажите номер до 100 символов, дату и заказчика");
        }
        number = value.strip();
        contractDate = date;
        customer = organization;
        notes = text == null || text.isBlank() ? null : text.strip();
        touch(actor);
    }

    public void touch(Long actor) {
        updatedAt = Instant.now();
        updatedById = actor;
    }

    public Long getId() {
        return id;
    }

    public String getNumber() {
        return number;
    }

    public LocalDate getContractDate() {
        return contractDate;
    }

    public Organization getCustomer() {
        return customer;
    }

    public String getNotes() {
        return notes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getCreatedById() {
        return createdById;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Long getUpdatedById() {
        return updatedById;
    }

    public Long getRevision() {
        return revision;
    }
}
