package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.List;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;

/**
 * A batch contains explicit changes; omitting an existing row never deletes it.
 */
public final class ProcurementLineBatch {

    private ProcurementLineBatch() {
    }

    public record Form(String revision, List<Row> rows) {
    }

    public record Row(Long id, Long projectItemId, BigDecimal quantity, String notes, boolean deleted) {
    }

    public record Problem(int index, String field, String message) {
    }

    public static final class Invalid extends IllegalArgumentException {

        private final Problem problem;

        Invalid(int index, String field, String message) {
            super(message);
            problem = new Problem(index, field, message);
        }

        public Problem problem() {
            return problem;
        }
    }

    public static String revision(Procurement order, List<ProcurementLine> rows) {
        // Only numeric IDs and server timestamps; no user-controlled text is embedded.
        var value = new StringBuilder().append(order.getId()).append(':').append(order.getSupplier().getId())
                .append(':').append(order.getContractLineId());
        for (var row : rows) {
            value.append('|').append(row.getId()).append(':').append(row.getUpdatedAt());
        }
        return value.toString();
    }
}
