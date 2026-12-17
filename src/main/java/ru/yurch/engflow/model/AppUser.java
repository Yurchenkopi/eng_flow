package ru.yurch.engflow.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Table;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.FetchType;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "app_users")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String username;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String passwordHash;
    private String fullName;
    private String email;
    private boolean enabled = true;
    private java.time.Instant createdAt;
    private java.time.Instant updatedAt;
    private java.time.Instant lastLoginAt;
    private long securityVersion = 0;
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "app_user_roles", joinColumns = @JoinColumn(name = "app_user_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role")
    private java.util.Set<UserRole> roles = new java.util.HashSet<>();

    public java.util.Set<UserRole> getRoles() {
        return roles;
    }

    public void setRoles(java.util.Set<UserRole> value) {
        roles = value;
    }

    @PrePersist
    void created() {
        createdAt = java.time.Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void updated() {
        updatedAt = java.time.Instant.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String value) {
        username = value;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String value) {
        passwordHash = value;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String value) {
        fullName = value;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String value) {
        email = value;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        enabled = value;
    }

    public java.time.Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(java.time.Instant value) {
        createdAt = value;
    }

    public java.time.Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(java.time.Instant value) {
        updatedAt = value;
    }

    public java.time.Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public void setLastLoginAt(java.time.Instant value) {
        lastLoginAt = value;
    }

    public long getSecurityVersion() {
        return securityVersion;
    }

    public void setSecurityVersion(long value) {
        securityVersion = value;
    }
}
