package ru.yurch.engflow.service;

import java.time.LocalDate;

public record PlannedDeliveryInfo(LocalDate date, boolean overdue, boolean preliminary) {
}
