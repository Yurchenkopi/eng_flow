package ru.yurch.engflow.service;

import java.util.Currency;
import java.util.List;
import java.util.Locale;

public final class CurrencySupport {

    public static final String DEFAULT_CODE = "RUB";
    private static final List<CurrencyOption> UI_OPTIONS = List.of(
            new CurrencyOption("RUB", "Российский рубль"),
            new CurrencyOption("USD", "Доллар США"),
            new CurrencyOption("EUR", "Евро"),
            new CurrencyOption("CNY", "Китайский юань"));

    private CurrencySupport() {
    }

    public static String normalize(String value) {
        String code = value == null || value.isBlank() ? DEFAULT_CODE : value.trim().toUpperCase(Locale.ROOT);
        try {
            Currency.getInstance(code);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Укажите корректный код валюты ISO 4217", exception);
        }
        return code;
    }

    public static List<CurrencyOption> uiOptions() {
        return UI_OPTIONS;
    }

    public record CurrencyOption(String code, String name) {
    }
}
