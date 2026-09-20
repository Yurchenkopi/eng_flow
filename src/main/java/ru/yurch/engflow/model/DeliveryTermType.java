package ru.yurch.engflow.model;

public enum DeliveryTermType {

    WORKING_DAYS("Рабочие дни"), CALENDAR_DAYS("Календарные дни"), FIXED_DATE("Конкретная дата");

    private final String displayName;

    DeliveryTermType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
