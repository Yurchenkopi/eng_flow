package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.Map;

public record ProcurementFinancialSummary(Map<String, BigDecimal> totals, int missingPriceLines) {

    public ProcurementFinancialSummary {
        totals = Map.copyOf(totals);
    }
}
