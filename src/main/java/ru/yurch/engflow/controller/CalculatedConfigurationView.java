package ru.yurch.engflow.controller;

import java.util.List;
import java.util.LinkedHashSet;
import ru.yurch.engflow.service.ProjectCostCalculationService;
import ru.yurch.engflow.service.ProjectCostCalculationService.Selection;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.service.CalculatedConfigurationService;
import ru.yurch.engflow.service.OrganizationService;

@Component
public class CalculatedConfigurationView {

    private final CalculatedConfigurationService configuration;
    private final OrganizationService organizations;
    private final ru.yurch.engflow.security.AccessService access;
    private final ProjectCostCalculationService costs;

    public CalculatedConfigurationView(
            CalculatedConfigurationService configuration,
            OrganizationService organizations,
            ru.yurch.engflow.security.AccessService access,
            ProjectCostCalculationService costs) {
        this.configuration = configuration;
        this.organizations = organizations;
        this.access = access;
        this.costs = costs;
    }

    void populate(
            Model model,
            List<ContractLine> selected,
            ContractStatus status,
            CalculatedConfigurationService.Filter filter,
            String base) {
        model.addAttribute("configurationWorkspace", true);
        var view = configuration.view(selected, status, filter);
        model.addAttribute("configuration", view);
        model.addAttribute("filters", filter);
        model.addAttribute("statuses", ProcurementStatus.values());
        model.addAttribute("suppliers", organizations.findSuppliers());
        var requested = filter.costItems();
        var costKeys = new LinkedHashSet<String>();
        if (requested != null && status == ContractStatus.DRAFT) {
            model.addAttribute("costNotice", "Расчёт по договорам доступен для действующих договоров.");
        } else if (requested != null) {
            var selection = selectedCosts(view, requested);
            selection.forEach(part -> costKeys.add(part.contractLineId() + ":" + part.projectItemId()));
            if (selection.isEmpty()) {
                model.addAttribute("costNotice", "Выбранные позиции отсутствуют в текущем представлении. Выберите позиции заново.");
            } else {
                model.addAttribute("costCalculation", costs.forSelection(selection));
                if (costKeys.size() != new LinkedHashSet<>(requested).size()) {
                    model.addAttribute("costNotice", "Позиции, скрытые фильтрами или исключённые из контекста, не включены в расчёт.");
                }
            }
        }
        model.addAttribute("costSelection", costKeys);
        model.addAttribute("configurationPath", base);
        model.addAttribute("selectionKey", base + ":" + selected.stream().map(l -> l.getId().toString()).sorted()
                .collect(Collectors.joining(",")) + ":" + status);
        model.addAttribute("planning", status == ContractStatus.DRAFT);
        model.addAttribute("canBuy", status == ContractStatus.ACTIVE
                && selected.stream().map(l -> l.getProject().getId()).distinct().anyMatch(access::project));
    }

    String summary(Model model, List<ContractLine> selected, CalculatedConfigurationService.Filter filter) {
        if (filter.costItems() != null && !filter.costItems().isEmpty() && !selected.isEmpty()) {
            var view = configuration.view(selected, ContractStatus.ACTIVE, filter);
            var selection = selectedCosts(view, filter.costItems());
            if (!selection.isEmpty()) {
                model.addAttribute("costCalculation", costs.forSelection(selection));
            }
        }
        return "project-items/configuration-cost :: liveSelectionAmount";
    }

    static List<Selection> selectedCosts(CalculatedConfigurationService.View view, List<String> requested) {
        var keys = new LinkedHashSet<>(requested);
        return view.rows().stream().flatMap(row -> row.parts().stream())
                .filter(part -> keys.contains(part.source().lineId() + ":" + part.source().itemId()))
                .map(part -> new Selection(part.source().projectId(), part.source().lineId(),
                        part.source().itemId(), part.visible()))
                .toList();
    }
}
