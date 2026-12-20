package ru.yurch.engflow.model;

public enum ContractStatus {

    DRAFT("Подготовка"), ACTIVE("В работе"), COMPLETED("Завершено"), CANCELLED("Отменено");

    private final String label;

    ContractStatus(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
