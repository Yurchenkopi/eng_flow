package ru.yurch.engflow.model;

public enum ProcurementStatus {

    NOT_PLANNED("Не запланировано"), PLANNED("В закупке"), PARTIALLY_REQUESTED("Частично запрошено"), REQUESTED(
            "Запрошено"), PARTIALLY_ORDERED("Частично заказано"), ORDERED(
                    "Заказано"), PARTIALLY_RECEIVED("Частично получено"), RECEIVED("Получено"), IN_STOCK("В наличии");

    private final String displayName;

    ProcurementStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean hasOrderOrReceipt() {
        return this == PARTIALLY_ORDERED || this == ORDERED || this == PARTIALLY_RECEIVED || this == RECEIVED;
    }

    public String getCssClass() {
        return switch (this) {
            case NOT_PLANNED, PLANNED -> "procurement-planned";
            case PARTIALLY_REQUESTED, REQUESTED -> "procurement-requested";
            case PARTIALLY_ORDERED, ORDERED -> "procurement-order";
            case PARTIALLY_RECEIVED -> "procurement-partial-received";
            case RECEIVED, IN_STOCK -> "procurement-received";
        };
    }
}
