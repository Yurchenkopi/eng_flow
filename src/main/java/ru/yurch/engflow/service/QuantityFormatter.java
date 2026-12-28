package ru.yurch.engflow.service;

import java.math.BigDecimal;
import org.springframework.stereotype.Component;

/**
 * Display text only. HTML number inputs and JSON carry unlocalized decimal
 * strings.
 */
@Component("qty")
public class QuantityFormatter {

    public String format(BigDecimal quantity) {
        return quantity == null ? "—" : text(quantity);
    }

    public static String text(BigDecimal quantity) {
        return quantity.stripTrailingZeros().toPlainString().replace('.', ',');
    }
}
