package ru.yurch.engflow.controller;

import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.service.CalculatedConfigurationService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.SupplierInvoiceService;

@Component
public class CalculatedConfigurationView {

    private final CalculatedConfigurationService configuration;
    private final SupplierInvoiceService invoices;
    private final OrganizationService organizations;
    private final ru.yurch.engflow.security.AccessService access;

    public CalculatedConfigurationView(
            CalculatedConfigurationService configuration,
            SupplierInvoiceService invoices,
            OrganizationService organizations,
            ru.yurch.engflow.security.AccessService access) {
        this.configuration = configuration;
        this.invoices = invoices;
        this.organizations = organizations;
        this.access = access;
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
        var lineIds = selected.stream().map(ContractLine::getId).toList();
        var costKeys = new java.util.HashSet<>(filter.costItems() == null ? List.of() : filter.costItems());
        if (!costKeys.isEmpty()) {
            var visible = view.rows().stream().flatMap(row -> row.parts().stream())
                    .map(part -> part.source().lineId() + ":" + part.source().itemId()).collect(Collectors.toSet());
            costKeys.retainAll(visible);
        }
        model.addAttribute("costSelection", costKeys);
        model.addAttribute("cost", invoices.contractCosts(lineIds, costKeys));
        model.addAttribute("configurationPath", base);
        model.addAttribute("selectionKey", base + ":" + selected.stream().map(l -> l.getId().toString()).sorted()
                .collect(Collectors.joining(",")) + ":" + status);
        model.addAttribute("planning", status == ContractStatus.DRAFT);
        model.addAttribute("canBuy", status == ContractStatus.ACTIVE
                && selected.stream().map(l -> l.getProject().getId()).distinct().anyMatch(access::project));
    }
}
