package ru.yurch.engflow.model;

public enum LaserCuttingStatus {

    DRAFT("Черновик"), ORDERED("Заказано"), COMPLETED("Выполнено");

    private final String displayName;

    LaserCuttingStatus(String value) {
        displayName = value;
    }

    public String getDisplayName() {
        return displayName;
    }
}
