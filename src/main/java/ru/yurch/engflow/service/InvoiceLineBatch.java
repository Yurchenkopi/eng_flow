package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import ru.yurch.engflow.model.DeliveryTermType;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;

/**
 * Form input is intentionally separate from persisted entities and from
 * receipt/payment attributes.
 */
public final class InvoiceLineBatch {

    private InvoiceLineBatch() {
    }

    public record Form(String revision, List<Row> rows) {
    }

    public record Row(Long id, Long procurementLineId, String quantity, String unitPrice, String notes,
            String deliveryTermType, String deliveryTermDays, String plannedDeliveryDate, Boolean deleted) {
    }

    public record Problem(int index, String field, String message) {
    }

    public static final class Invalid extends IllegalArgumentException {

        private final List<Problem> problems;

        Invalid(List<Problem> problems) {
            super("Проверьте отмеченные позиции. Изменения не сохранены.");
            this.problems = List.copyOf(problems);
        }

        public List<Problem> problems() {
            return problems;
        }
    }

    public static String revision(SupplierInvoice invoice, Long procurementId, List<SupplierInvoiceLine> lines) {
        var state = new StringBuilder();
        append(state, invoice.getId(), procurementId, invoice.getCurrencyCode(), invoice.getPaymentSubmittedDate(), invoice.getPaidDate());
        // Both readers use the same repository query, ordered by invoice line id.
        for (var line : lines) {
            append(state, line.getId(), line.getProcurementLine().getId(), line.getQuantity(), line.getUnitPrice(), line.getNotes(),
                    line.getDeliveryTermType(), line.getDeliveryTermDays(), line.getPlannedDeliveryDate());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(state.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Отсутствует SHA-256", ex);
        }
    }

    private static void append(StringBuilder result, Object... fields) {
        for (var value : fields) {
            if (value == null) {
                result.append("-1:");
            } else {
                String text = value.toString();
                result.append(text.length()).append(':').append(text);
            }
        }
    }

    static SupplierInvoiceLine values(Row row, int index, List<Problem> errors) {
        var value = new SupplierInvoiceLine();
        value.setQuantity(decimal(row.quantity(), false, 4, index, "quantity", errors));
        value.setUnitPrice(decimal(row.unitPrice(), true, 2, index, "unitPrice", errors));
        value.setNotes(row.notes() == null || row.notes().isBlank() ? null : row.notes().strip());
        if (row.deliveryTermType() == null || row.deliveryTermType().isBlank()) {
            return value;
        }
        try {
            value.setDeliveryTermType(DeliveryTermType.valueOf(row.deliveryTermType()));
        } catch (IllegalArgumentException ex) {
            errors.add(new Problem(index, "deliveryTermType", "Выберите вариант срока поставки"));
            return value;
        }
        if (value.getDeliveryTermType() == DeliveryTermType.FIXED_DATE) {
            try {
                value.setPlannedDeliveryDate(LocalDate.parse(row.plannedDeliveryDate() == null ? "" : row.plannedDeliveryDate()));
                if (value.getPlannedDeliveryDate().getYear() < 1 || value.getPlannedDeliveryDate().getYear() > 9999) {
                    errors.add(new Problem(index, "plannedDeliveryDate", "Укажите дату с четырёхзначным годом"));
                }
            } catch (DateTimeParseException ex) {
                errors.add(new Problem(index, "plannedDeliveryDate", "Укажите плановую дату поставки"));
            }
        } else {
            try {
                int days = Integer.parseInt(row.deliveryTermDays());
                if (days < 1) {
                    throw new NumberFormatException();
                }
                value.setDeliveryTermDays(days);
            } catch (NumberFormatException ex) {
                errors.add(new Problem(index, "deliveryTermDays", "Укажите целое положительное количество дней"));
            }
        }
        return value;
    }

    private static BigDecimal decimal(String raw, boolean optional, int scale, int index, String field, List<Problem> errors) {
        if (raw == null || raw.isBlank()) {
            if (!optional) {
                errors.add(new Problem(index, field, "Укажите количество"));
            }
            return null;
        }
        String text = raw.strip().replace(',', '.');
        if (text.length() <= 64 && text.matches("[0-9]+(?:\\.[0-9]+)?")) {
            BigDecimal number = new BigDecimal(text).stripTrailingZeros();
            if ((optional || number.signum() > 0) && number.precision() - number.scale() <= 15 && number.scale() <= scale) {
                return number.setScale(Math.max(0, number.scale()));
            }
        }
        errors.add(new Problem(index, field, optional
                ? "Укажите неотрицательную цену, до 15 цифр до запятой и 2 после, либо оставьте поле пустым"
                : "Укажите положительное количество, до 15 цифр до запятой и 4 после"));
        return null;
    }
}
