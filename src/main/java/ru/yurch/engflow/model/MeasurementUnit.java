package ru.yurch.engflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.math.BigDecimal;

@Entity
@Table(name = "measurement_units", uniqueConstraints = @UniqueConstraint(name = "uk_measurement_units_name", columnNames = "name"))
public class MeasurementUnit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @NotBlank
    @Column(nullable = false, length = 30)
    private String name;
    @NotBlank
    @Column(name = "full_name", nullable = false, length = 120)
    private String fullName;
    @Column(name = "quantity_step", nullable = false, precision = 19, scale = 4)
    private BigDecimal quantityStep;
    @Column(nullable = false)
    private boolean active = true;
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

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String value) {
        fullName = value;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean value) {
        active = value;
    }

    public BigDecimal getQuantityStep() {
        if (quantityStep == null) {
            return null;
        }
        BigDecimal step = quantityStep.stripTrailingZeros();
        return step.scale() < 0 ? step.setScale(0) : step;
    }

    public void setQuantityStep(BigDecimal value) {
        quantityStep = value;
    }

    /**
     * Exact, nonnegative multiple representable in NUMERIC(19,4); never rounds
     * input.
     */
    public static boolean matchesStep(BigDecimal quantity, BigDecimal step) {
        if (quantity == null || quantity.signum() < 0 || step == null || step.signum() <= 0) {
            return false;
        }
        BigDecimal normalized = quantity.stripTrailingZeros();
        return normalized.scale() <= 4 && (long) normalized.precision() - normalized.scale() <= 15
                && normalized.remainder(step).signum() == 0;
    }

    public boolean isValidQuantity(BigDecimal quantity) {
        return quantity != null && quantity.signum() > 0 && matchesStep(quantity, getQuantityStep());
    }
}
