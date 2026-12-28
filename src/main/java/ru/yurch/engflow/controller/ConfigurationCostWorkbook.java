package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import ru.yurch.engflow.service.CostWorkbook;
import ru.yurch.engflow.service.ProjectCostCalculation;
import ru.yurch.engflow.service.ProjectCostCalculation.InvoiceCost;
import ru.yurch.engflow.service.ProjectCostCalculation.ItemCost;
import ru.yurch.engflow.service.ProjectCostCalculation.MoneyTotals;

final class ConfigurationCostWorkbook {

    private ConfigurationCostWorkbook() {
    }

    static ResponseEntity<byte[]> response(ProjectCostCalculation calculation) {
        if (calculation == null || calculation.items().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Нет выбранных позиций для расчёта");
        }
        List<List<?>> rows = new ArrayList<>();
        for (var item : calculation.items()) {
            String context = item.contexts().stream().map(c -> c.projectDesignation()
                    + (c.contractNumber() == null ? "" : " / № " + c.contractNumber())).distinct().collect(Collectors.joining("; "));
            rows.add(Arrays.asList("Потребность", item.designation(), item.name(), context, item.quantity(), item.unit(),
                    null, null, null, null, null, null, null));
            if (!calculation.perInstallation()) {
                for (var invoice : item.invoices()) {
                    addSource(rows, "По счетам", item, invoice, invoice.quantity(), invoice.lineCost(), invoice.rubles());
                }
                addTotals(rows, "Итого по счетам", item, item.actual());
                if (item.ambiguousAllocation()) {
                    rows.add(List.of("Распределение по разделам не определено"));
                }
            }
            var latest = item.latestPrice();
            if (latest != null) {
                BigDecimal amount = item.estimate().totals().get(latest.currencyCode());
                addSource(rows, "Оценка", item, latest, item.quantity(), amount, item.estimate().rubles());
            } else {
                rows.add(Arrays.asList("Оценка: нет цены", item.designation(), item.name(), context, item.quantity(), item.unit()));
            }
            addTotals(rows, "Итого оценка", item, item.estimate());
        }
        if (!calculation.perInstallation()) {
            addTotals(rows, "Общий итог по счетам", null, calculation.actual());
        }
        addTotals(rows, "Общий итог оценки", null, calculation.estimate());
        var bytes = CostWorkbook.workbook((calculation.perInstallation() ? "Оценка на одну установку: " : "Расчёт комплектации: ")
                + calculation.context(),
                List.of("Вид расчёта", "Обозначение", "Наименование", "Проект / договор", "Количество",
                        "Ед.", "Цена", "Сумма", "Валюта", "Руб. эквивалент", "Источник", "Курс", "Дата курса"),
                rows);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=configuration-cost.xlsx")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).body(bytes);
    }

    private static void addSource(
            List<List<?>> rows,
            String label,
            ItemCost item,
            InvoiceCost invoice,
            BigDecimal quantity,
            BigDecimal amount,
            BigDecimal rubles) {
        String context = invoice.projectDesignation() + (invoice.contractNumber() == null ? "" : " / № " + invoice.contractNumber());
        String source = invoice.supplier() + ", счёт № " + invoice.invoiceNumber() + " от " + invoice.invoiceDate();
        rows.add(Arrays.asList(label, item.designation(), item.name(), context, quantity, item.unit(), invoice.unitPrice(),
                amount, invoice.currencyCode(), rubles, source, invoice.exchangeRate(), invoice.exchangeRateDate()));
    }

    private static void addTotals(List<List<?>> rows, String label, ItemCost item, MoneyTotals totals) {
        String designation = item == null ? null : item.designation();
        String name = item == null ? null : item.name();
        totals.totals().forEach((currency, amount) -> rows.add(Arrays.asList(label, designation, name, null,
                null, null, null, amount, currency, null)));
        String note = totals.incomplete()
                ? "Неполный итог: без цены " + totals.missingPrices() + ", без курса "
                        + totals.missingRates() + ", без покрытия " + totals.missingCoverage()
                : "";
        rows.add(Arrays.asList(label + " (руб.)", designation, name, null, null, null, null, null, null, totals.rubles(), note));
    }
}
