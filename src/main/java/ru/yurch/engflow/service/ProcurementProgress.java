package ru.yurch.engflow.service;

import java.math.BigDecimal;
import ru.yurch.engflow.model.ProcurementStatus;

public record ProcurementProgress(
        ProcurementStatus status,
        BigDecimal plannedQuantity,
        BigDecimal requestedQuantity,
        BigDecimal orderedQuantity,
        BigDecimal receivedQuantity,
        BigDecimal requiredQuantity) {

    public ProcurementProgress(
            ProcurementStatus status,
            BigDecimal plannedQuantity,
            BigDecimal requestedQuantity,
            BigDecimal orderedQuantity,
            BigDecimal requiredQuantity) {
        this(status, plannedQuantity, requestedQuantity, orderedQuantity, BigDecimal.ZERO, requiredQuantity);
    }

    public ProcurementProgress(
            ProcurementStatus status,
            BigDecimal requestedQuantity,
            BigDecimal orderedQuantity,
            BigDecimal requiredQuantity) {
        this(status, requestedQuantity, requestedQuantity, orderedQuantity, BigDecimal.ZERO, requiredQuantity);
    }

    public String getDisplay() {
        if (status == ProcurementStatus.NOT_PLANNED) {
            return "—";
        }
        if (status == ProcurementStatus.PLANNED) {
            return "В закупке: " + plannedQuantity.stripTrailingZeros().toPlainString() + " / "
                    + requiredQuantity.stripTrailingZeros().toPlainString();
        }
        if (status == ProcurementStatus.PARTIALLY_RECEIVED || status == ProcurementStatus.RECEIVED) {
            return "Получено: " + receivedQuantity.stripTrailingZeros().toPlainString() + " / "
                    + requiredQuantity.stripTrailingZeros().toPlainString();
        }
        if (status == ProcurementStatus.PARTIALLY_ORDERED || status == ProcurementStatus.ORDERED) {
            return "Заказано: " + orderedQuantity.stripTrailingZeros().toPlainString() + " / "
                    + requiredQuantity.stripTrailingZeros().toPlainString();
        }
        return "Запрошено: " + requestedQuantity.stripTrailingZeros().toPlainString() + " / "
                + requiredQuantity.stripTrailingZeros().toPlainString();
    }

    public String getCssClass() {
        return status == ProcurementStatus.NOT_PLANNED ? "" : status.getCssClass();
    }
}
