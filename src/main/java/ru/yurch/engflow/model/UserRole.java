package ru.yurch.engflow.model;

public enum UserRole {

    ADMIN("Администратор"), LEAD_ENGINEER("Ведущий инженер"), ACCOUNTANT("Бухгалтер"), USER("Пользователь");

    private final String displayName;

    UserRole(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
