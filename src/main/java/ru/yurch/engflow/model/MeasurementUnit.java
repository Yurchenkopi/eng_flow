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
import java.util.Locale;

@Entity
@Table(name = "measurement_units", uniqueConstraints = @UniqueConstraint(name = "uk_measurement_units_name", columnNames = "name"))
public class MeasurementUnit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @NotBlank
    @Column(nullable = false, length = 30)
    private String name;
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

    public BigDecimal getQuantityStep() {
        return stepFor(name);
    }

    /** Business increment for a unit, independent of the database column scale. */
    public static BigDecimal stepFor(String name) {
        String value = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        return "шт".equals(value) || "шт.".equals(value)
                ? BigDecimal.ONE
                : ("кг".equals(value) || "м".equals(value) ? new BigDecimal("0.1") : new BigDecimal("0.0001"));
    }

    public boolean isValidQuantity(BigDecimal quantity) {
        return quantity != null && quantity.signum() > 0 && quantity.remainder(getQuantityStep()).signum() == 0;
    }
}
