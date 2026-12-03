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
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

@Entity
@Table(name = "laser_cutting_items")
public class LaserCuttingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "laser_cutting_order_id", nullable = false)
    private LaserCuttingOrder laserCuttingOrder;
    @NotBlank(message = "Укажите обозначение")
    @Column(nullable = false)
    private String designation;
    @NotBlank(message = "Укажите наименование")
    @Column(nullable = false)
    private String name;
    @NotNull(message = "Укажите количество")
    @DecimalMin(value = "0.0001", message = "Количество должно быть положительным")
    @Digits(integer = 15, fraction = 4)
    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal quantity;

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public LaserCuttingOrder getLaserCuttingOrder() {
        return laserCuttingOrder;
    }

    public void setLaserCuttingOrder(LaserCuttingOrder value) {
        laserCuttingOrder = value;
    }

    public String getDesignation() {
        return designation;
    }

    public void setDesignation(String value) {
        designation = value;
    }

    public String getName() {
        return name;
    }

    public void setName(String value) {
        name = value;
    }

    public BigDecimal getQuantity() {
        return quantity;
    }

    public void setQuantity(BigDecimal value) {
        quantity = value;
    }
}
