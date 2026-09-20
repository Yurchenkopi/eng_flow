package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component("money")
public class MoneyFormatter {

    private static final Locale DISPLAY_LOCALE = Locale.forLanguageTag("ru-RU");
    private static final Map<String, String> SYMBOLS = Map.of("RUB", "₽", "USD", "$", "EUR", "€", "CNY", "¥");

    public String format(BigDecimal amount, String currencyCode) {
        if (amount == null) {
            return "Цена не указана";
        }
        String code = CurrencySupport.normalize(currencyCode);
        DecimalFormat number = (DecimalFormat) NumberFormat.getNumberInstance(DISPLAY_LOCALE);
        number.applyPattern("#,##0.00");
        String symbol = SYMBOLS.getOrDefault(code, Currency.getInstance(code).getSymbol(DISPLAY_LOCALE));
        if (symbol.equals(code)) {
            return number.format(amount) + " " + code;
        }
        return number.format(amount) + " " + symbol;
    }
}
