package ru.yurch.engflow.service;

import java.math.BigDecimal;

public record InvoiceAmountSummary(String currencyCode, BigDecimal knownTotal, int missingPriceLines, String dates,
        BigDecimal rubles) {

    public boolean complete() {
        return missingPriceLines == 0;
    }
}
