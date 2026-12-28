package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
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

    /**
     * The invoice's stored rate is the number of roubles per one unit of its
     * currency. Null denotes an amount that cannot be converted, not a monetary
     * zero.
     */
    public static BigDecimal rubleEquivalent(String currency, BigDecimal amount, BigDecimal rate) {
        if (amount == null) {
            return null;
        }
        if (DEFAULT_CODE.equals(normalize(currency))) {
            return amount;
        }
        return rate != null && rate.signum() > 0 ? amount.multiply(rate) : null;
    }

    static BigDecimal validateRate(BigDecimal rate, LocalDate rateDate) {
        if (rate == null && rateDate == null) {
            return null;
        }
        if (rate == null || rateDate == null) {
            throw new IllegalArgumentException("Укажите курс и дату курса либо оставьте оба поля пустыми");
        }
        if (rateDate.getYear() < 1 || rateDate.getYear() > 9999) {
            throw new IllegalArgumentException("Укажите дату курса с четырёхзначным годом");
        }
        if (rate.signum() <= 0) {
            throw new IllegalArgumentException("Курс валюты должен быть больше нуля");
        }
        if (rate.compareTo(new BigDecimal("1000000000000")) >= 0 || rate.stripTrailingZeros().scale() > 8) {
            throw new IllegalArgumentException("Укажите курс: до 12 цифр до запятой и 8 после неё");
        }
        return rate.stripTrailingZeros();
    }

    public static List<CurrencyOption> uiOptions() {
        return UI_OPTIONS;
    }

    public record CurrencyOption(String code, String name) {
    }
}
