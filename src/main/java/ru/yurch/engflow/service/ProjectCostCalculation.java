package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Immutable snapshot of a read-only cost analysis; all amounts are unrounded
 * until display/export.
 */
public record ProjectCostCalculation(
        List<ItemCost> items,
        Map<String, BigDecimal> totals,
        int missingPriceLines,
        int incompleteItemCount,
        String context,
        long installations,
        boolean perInstallation,
        MoneyTotals actual,
        MoneyTotals estimate) {

    public ProjectCostCalculation {
        items = List.copyOf(items);
        totals = Map.copyOf(totals);
    }

    /** Compatibility with the original cost endpoint and its tests. */
    public ProjectCostCalculation(List<ItemCost> items, Map<String, BigDecimal> totals, int missingPriceLines, int incompleteItemCount) {
        this(items, totals, missingPriceLines, incompleteItemCount, "", 0, false,
                new MoneyTotals(totals, totals.get("RUB"), missingPriceLines, 0), MoneyTotals.empty());
    }

    public boolean ambiguousAllocation() {
        return items.stream().anyMatch(ItemCost::ambiguousAllocation);
    }

    public record MoneyTotals(Map<String, BigDecimal> totals, BigDecimal rubles, int missingPrices, int missingRates, int missingCoverage) {

        public MoneyTotals {
            totals = Map.copyOf(totals);
        }

        public MoneyTotals(Map<String, BigDecimal> totals, BigDecimal rubles, int missingPrices, int missingRates) {
            this(totals, rubles, missingPrices, missingRates, 0);
        }

        public static MoneyTotals empty() {
            return new MoneyTotals(Map.of(), null, 0, 0);
        }

        public boolean incomplete() {
            return missingPrices > 0 || missingRates > 0 || missingCoverage > 0;
        }
    }

    public record SelectionContext(Long projectId, String projectDesignation, Long contractLineId, String contractNumber,
            BigDecimal quantity) {
    }

    public record ItemCost(
            Long projectItemId,
            String designation,
            String name,
            List<InvoiceCost> invoices,
            Map<String, BigDecimal> totals,
            int missingPriceLines,
            String unit,
            BigDecimal quantity,
            BigDecimal invoicedQuantity,
            BigDecimal pricedQuantity,
            MoneyTotals actual,
            MoneyTotals estimate,
            InvoiceCost latestPrice,
            List<SelectionContext> contexts,
            boolean ambiguousAllocation) {

        public ItemCost {
            invoices = List.copyOf(invoices);
            totals = Map.copyOf(totals);
            contexts = List.copyOf(contexts);
        }

        public boolean incomplete() {
            return actual.incomplete() || invoices.isEmpty();
        }
    }

    public record InvoiceCost(
            Long lineId,
            Long invoiceId,
            String invoiceNumber,
            LocalDate invoiceDate,
            Long supplierId,
            String supplier,
            BigDecimal quantity,
            String unit,
            String currencyCode,
            BigDecimal unitPrice,
            BigDecimal lineCost,
            Long projectId,
            String projectDesignation,
            Long contractLineId,
            String contractNumber,
            BigDecimal exchangeRate,
            LocalDate exchangeRateDate,
            BigDecimal rubles,
            String designation,
            String name) {

        public boolean hasPrice() {
            return unitPrice != null;
        }

        public BigDecimal unitPriceRubles() {
            return CurrencySupport.rubleEquivalent(currencyCode, unitPrice, exchangeRate);
        }
    }

    public record ProjectGroup(Long projectId, String projectDesignation, Long contractLineId, String contractNumber,
            MoneyTotals total, List<InvoiceCost> sources) {
    }

    public record InvoiceCosts(int invoiceCount, List<ProjectGroup> groups, MoneyTotals total, int withoutLines) {
    }

    public record ContractCost(Long contractId, Long contractLineId, String contractNumber, long installations, MoneyTotals total,
            BigDecimal perInstallationRubles) {
    }

    public record ProjectSummary(Long projectId, long installations, MoneyTotals total, BigDecimal perInstallationRubles,
            List<ContractCost> contracts, MoneyTotals unallocated) {
    }
}
