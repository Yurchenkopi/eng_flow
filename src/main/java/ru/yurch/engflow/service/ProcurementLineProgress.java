package ru.yurch.engflow.service;

import java.math.BigDecimal;

public record ProcurementLineProgress(BigDecimal orderedQuantity, BigDecimal receivedQuantity, BigDecimal remainingToReceive) {
}
