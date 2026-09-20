package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record ProjectCostCalculation(
        List<ItemCost> items,
        Map<String, BigDecimal> totals,
        int missingPriceLines,
        int incompleteItemCount) {

    public ProjectCostCalculation {
        totals = Map.copyOf(totals);
    }

    public record ItemCost(
            Long projectItemId,
            String designation,
            String name,
            List<InvoiceCost> invoices,
            Map<String, BigDecimal> totals,
            int missingPriceLines) {

        public ItemCost {
            totals = Map.copyOf(totals);
        }

        public boolean incomplete() {
            return invoices.isEmpty() || missingPriceLines > 0;
        }
    }

    public record InvoiceCost(
            String invoiceNumber,
            LocalDate invoiceDate,
            String supplier,
            BigDecimal quantity,
            String unit,
            String currencyCode,
            BigDecimal unitPrice,
            BigDecimal lineCost) {

        public boolean hasPrice() {
            return unitPrice != null;
        }
    }
}
