package ru.yurch.engflow.controller;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.LinkedHashSet;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import ru.yurch.engflow.service.CostWorkbook;
import ru.yurch.engflow.service.ProjectCostCalculation;
import ru.yurch.engflow.service.ProjectCostCalculationService;

@Controller
@RequestMapping("/invoices")
public class InvoiceCostController {

    private final ProjectCostCalculationService costs;

    public InvoiceCostController(ProjectCostCalculationService costs) {
        this.costs = costs;
    }

    @GetMapping("/cost")
    public String calculate(@RequestParam(required = false) List<Long> invoiceIds, Model model) {
        List<Long> selection = selected(invoiceIds);
        var result = costs.forInvoices(selection);
        model.addAttribute("selectedInvoiceIds", selection);
        model.addAttribute("cost", result);
        return "supplier-invoices/cost";
    }

    @GetMapping("/cost.xlsx")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) List<Long> invoiceIds) {
        List<Long> selection = selected(invoiceIds);
        var cost = costs.forInvoices(selection);
        List<List<?>> rows = new ArrayList<>();
        for (var group : cost.groups()) {
            for (var source : group.sources()) {
                rows.add(Arrays.asList(
                        source.projectDesignation(), source.contractNumber(), source.designation(), source.name(),
                        source.invoiceNumber(), source.invoiceDate(), source.supplier(), source.quantity(), source.unit(),
                        source.unitPrice(), source.lineCost(), source.currencyCode(), source.exchangeRate(),
                        source.exchangeRateDate(), source.rubles(), source.hasPrice() ? "" : "Цена не указана"));
            }
            appendTotal(rows, group.projectDesignation(), group.contractNumber(), "Итого по группе", group.total());
        }
        appendTotal(rows, null, null, "Общий итог", cost.total());
        if (cost.withoutLines() > 0) {
            rows.add(List.of("Счетов без позиций: " + cost.withoutLines()));
        }
        byte[] bytes = CostWorkbook.workbook("Стоимость выбранных счетов · " + LocalDate.now()
                + " · счетов: " + cost.invoiceCount(),
                List.of("Проект", "Договор", "Обозначение", "Наименование", "Счет", "Дата счета", "Поставщик",
                        "Количество", "Ед.", "Цена", "Сумма", "Валюта", "Курс", "Дата курса", "Сумма, RUB", "Примечание"),
                rows);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=invoice-cost.xlsx").body(bytes);
    }

    private void appendTotal(List<List<?>> rows, String project, String contract, String label, ProjectCostCalculation.MoneyTotals total) {
        total.totals().forEach((currency, amount) -> rows.add(Arrays.asList(project, contract, null, label + " в исходной валюте",
                null, null, null, null, null, null, amount, currency, null, null, null, null)));
        rows.add(Arrays.asList(project, contract, null, label + " в рублях", null, null, null, null,
                null, null, null, null, null, null, total.rubles(),
                total.incomplete()
                        ? "Неполный итог: без цены " + total.missingPrices() + ", без курса " + total.missingRates()
                                + ", неполное покрытие " + total.missingCoverage()
                        : null));
    }

    private List<Long> selected(List<Long> invoiceIds) {
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Выберите счета для расчета");
        }
        return List.copyOf(new LinkedHashSet<>(invoiceIds));
    }
}
