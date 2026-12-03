package ru.yurch.engflow.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.model.ProjectStatus;

public record Dashboard(List<ProjectRow> projects, Map<Category, Long> counts, List<Issue> issues, int page, int pages) {

    public enum Category {

        OVERDUE("Просроченные поставки"), PAYMENT("Счета к передаче на оплату"), REQUEST("Запросы без полного покрытия счетами"), DEMAND(
                "Позиции с незапланированной потребностью"), WORKSHOP("Позиции с остатком к передаче в цех");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public record ProjectRow(long id, String designation, String name, ProjectStatus status, int items, long percent,
            Map<ProcurementStatus, Integer> states) {
    }

    public record Issue(Category category, String project, String supplier, String subject, LocalDate date, String reason, String path) {
    }
}
