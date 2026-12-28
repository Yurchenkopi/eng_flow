package ru.yurch.engflow.controller;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Controller;
import org.springframework.http.ResponseEntity;
import ru.yurch.engflow.service.ProjectCostCalculation;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.service.CalculatedConfigurationService;
import ru.yurch.engflow.service.ContractService;
import ru.yurch.engflow.service.LaserCuttingService;
import ru.yurch.engflow.service.MaterialTransferService;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.SupplierInvoiceService;
import ru.yurch.engflow.service.TransferActService;

@Controller
@RequestMapping("/contracts/{id}")
public class ContractWorkspaceController {

    private final ContractService contracts;
    private final CalculatedConfigurationView calculated;
    private final ProcurementService procurements;
    private final MaterialTransferService materials;
    private final LaserCuttingService lasers;
    private final TransferActService acts;
    private final SupplierInvoiceService invoices;
    private final ru.yurch.engflow.security.AccessService access;

    public ContractWorkspaceController(
            ContractService contracts,
            CalculatedConfigurationView calculated,
            ProcurementService procurements,
            MaterialTransferService materials,
            LaserCuttingService lasers,
            TransferActService acts,
            SupplierInvoiceService invoices,
            ru.yurch.engflow.security.AccessService access) {
        this.contracts = contracts;
        this.calculated = calculated;
        this.procurements = procurements;
        this.materials = materials;
        this.lasers = lasers;
        this.acts = acts;
        this.invoices = invoices;
        this.access = access;
    }

    @GetMapping
    public String details(@PathVariable Long id, @RequestParam(required = false) String contractLineIds, Model model) {
        var selected = context(id, contractLineIds, false, model);
        model.addAttribute("tab", "overview");
        model.addAttribute("canEditProjects", contracts.details(id).stream().anyMatch(l -> access.project(l.getProject().getId())));
        model.addAttribute("cost", invoices.contractCosts(selected.stream().map(ContractLine::getId).toList()));
        return "contracts/details";
    }

    @GetMapping("/configuration")
    public String configuration(
            @PathVariable Long id,
            @RequestParam(required = false) String contractLineIds,
            @RequestParam(defaultValue = "false") boolean planning,
            @ModelAttribute("filters") CalculatedConfigurationService.Filter filter,
            Model model) {
        var selected = context(id, contractLineIds, planning, model);
        model.addAttribute("tab", "configuration");
        calculated.populate(model, selected, planning ? ContractStatus.DRAFT : ContractStatus.ACTIVE, filter,
                "/contracts/" + id + "/configuration");
        if (!planning && selected.size() == 1) {
            var line = selected.getFirst();
            model.addAttribute("singleLine", line);
            model.addAttribute("draftActs", acts.findDraftsByProject(line.getProject().getId()).stream()
                    .filter(a -> line.getId().equals(a.getContractLineId())).toList());
        }
        return "project-items/operational";
    }

    @PostMapping("/configuration/cost-summary")
    public String selectedSummary(
            @PathVariable Long id,
            @RequestParam String contractLineIds,
            @ModelAttribute("filters") CalculatedConfigurationService.Filter filter,
            Model model) {
        return calculated.summary(model, context(id, contractLineIds, false, model), filter);
    }

    @GetMapping(value = "/configuration", params = "costExport")
    public ResponseEntity<byte[]> exportSelected(
            @PathVariable Long id,
            @RequestParam(required = false) String contractLineIds,
            @ModelAttribute("filters") CalculatedConfigurationService.Filter filter,
            Model model) {
        configuration(id, contractLineIds, false, filter, model);
        return ConfigurationCostWorkbook.response((ProjectCostCalculation) model.getAttribute("costCalculation"));
    }

    @GetMapping("/{tab:procurements|material-transfers|laser-cutting|acts}")
    public String operations(
            @PathVariable Long id,
            @PathVariable String tab,
            @RequestParam(required = false) String contractLineIds,
            @RequestParam(defaultValue = "false") boolean history,
            Model model) {
        var selected = context(id, contractLineIds, false, history, model);
        model.addAttribute("tab", tab);
        model.addAttribute("editableLines",
                history ? List.of() : selected.stream().filter(l -> access.project(l.getProject().getId())).toList());
        Set<Long> lineIds = selected.stream().map(ContractLine::getId).collect(Collectors.toSet());
        switch (tab) {
            case "procurements" -> {
                var orders = procurements.findByContractLines(lineIds);
                model.addAttribute("documents", orders);
                model.addAttribute("statuses", procurements.statusesFor(orders));
            }
            case "material-transfers" -> model.addAttribute("documents", materials.findByContractLines(lineIds));
            case "laser-cutting" -> model.addAttribute("documents", lasers.findByContractLines(lineIds));
            case "acts" -> model.addAttribute("documents", acts.findByContractLines(lineIds));
            default -> throw new IllegalArgumentException("Неизвестный раздел договора");
        }
        return "contracts/operations";
    }

    private List<ContractLine> context(Long id, String ids, boolean planning, Model model) {
        return context(id, ids, planning, false, model);
    }

    private List<ContractLine> context(Long id, String ids, boolean planning, boolean history, Model model) {
        List<ContractLine> rows;
        try {
            rows = contracts.details(id);
        } catch (IllegalArgumentException exception) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,
                    exception.getMessage(), exception);
        }
        var eligible = rows.stream().filter(l -> history
                ? l.getStatus() != ContractStatus.DRAFT
                : l.getStatus() == (planning ? ContractStatus.DRAFT : ContractStatus.ACTIVE)).toList();
        var selected = ContractContext.select(eligible, ids);
        model.addAttribute("contract", rows.getFirst().getContract());
        model.addAttribute("rows", rows);
        model.addAttribute("contractMode", true);
        model.addAttribute("activeLines", eligible);
        model.addAttribute("hasDrafts", rows.stream().anyMatch(l -> l.getStatus() == ContractStatus.DRAFT));
        model.addAttribute("hasHistorical", rows.stream().anyMatch(l -> l.getStatus() == ContractStatus.COMPLETED
                || l.getStatus() == ContractStatus.CANCELLED));
        model.addAttribute("history", history);
        model.addAttribute("contractBase", "/contracts/" + id);
        ContractContext.populate(model, eligible, selected, false);
        if (history) {
            model.addAttribute("scopeLabel", "Документы: выбрано " + selected.size() + " из " + eligible.size() + " проектов");
        }
        return selected;
    }
}
