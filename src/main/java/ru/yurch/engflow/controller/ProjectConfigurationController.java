package ru.yurch.engflow.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectAssemblyService;
import ru.yurch.engflow.service.ProjectItemService;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.TransferActService;

@Controller
@RequestMapping("/projects/{projectId}/configuration")
public class ProjectConfigurationController {

    private final ProjectService projectService;
    private final ProjectItemService itemService;
    private final ProjectAssemblyService assemblyService;
    private final TransferActService transferActs;
    private final ru.yurch.engflow.service.ProcurementService procurements;
    private final OrganizationService organizations;
    private final ru.yurch.engflow.service.ProjectCostCalculationService costs;

    public ProjectConfigurationController(
            ProjectService projectService,
            ProjectItemService itemService,
            ProjectAssemblyService assemblyService,
            TransferActService transferActs,
            ru.yurch.engflow.service.ProcurementService procurements,
            OrganizationService organizations,
            ru.yurch.engflow.service.ProjectCostCalculationService costs) {
        this.projectService = projectService;
        this.itemService = itemService;
        this.assemblyService = assemblyService;
        this.transferActs = transferActs;
        this.procurements = procurements;
        this.organizations = organizations;
        this.costs = costs;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private CalculatedConfigurationView calculatedView;

    @GetMapping(params = {"contractLineId", "!contractLineIds"})
    public String calculated(
            @PathVariable Long projectId,
            @RequestParam(required = false) Long contractLineId,
            @ModelAttribute("filters") ru.yurch.engflow.service.CalculatedConfigurationService.Filter filter,
            Model model) {
        if (contractLineId == null) {
            return "redirect:/projects/" + projectId + "/configuration";
        }
        return calculatedSelected(projectId, filter, model);
    }

    @GetMapping(params = "contractLineIds")
    public String calculatedSelected(
            @PathVariable Long projectId,
            @ModelAttribute("filters") ru.yurch.engflow.service.CalculatedConfigurationService.Filter filter,
            Model model) {
        @SuppressWarnings("unchecked")
        var selected = (java.util.List<ru.yurch.engflow.model.ContractLine>) model.getAttribute("selectedLines");
        model.addAttribute("project", projectService.findById(projectId));
        model.addAttribute("contractMode", false);
        calculatedView.populate(model, selected == null ? java.util.List.of() : selected, ru.yurch.engflow.model.ContractStatus.ACTIVE,
                filter, "/projects/" + projectId + "/configuration");
        if (selected != null && selected.size() == 1) {
            var line = selected.getFirst();
            model.addAttribute("singleLine", line);
            model.addAttribute("draftActs", transferActs.findDraftsByProject(projectId).stream()
                    .filter(a -> line.getId().equals(a.getContractLineId())).toList());
        }
        return "project-items/operational";
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ru.yurch.engflow.service.CalculatedConfigurationService configurationService;

    @GetMapping(params = {"!contractLineId", "!contractLineIds"})
    public String engineering(
            @PathVariable Long projectId,
            @ModelAttribute("filters") ru.yurch.engflow.service.CalculatedConfigurationService.Filter filters,
            @RequestParam(required = false) Long assemblyId,
            @RequestParam(required = false) Long createSupplierId,
            @RequestParam(defaultValue = "name") String sort,
            @RequestParam(defaultValue = "asc") String direction,
            Model model) {
        model.addAttribute("engineeringFilters", filters);
        return configuration(projectId, filters.search(), assemblyId, filters.supplierId(), createSupplierId, sort, direction, model);
    }

    public String configuration(
            @PathVariable Long projectId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Long assemblyId,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Long createSupplierId,
            @RequestParam(defaultValue = "name") String sort,
            @RequestParam(defaultValue = "asc") String direction,
            Model model) {
        model.addAttribute("configurationWorkspace", true);
        model.addAttribute("configurationPath", "/projects/" + projectId + "/configuration");
        model.addAttribute("project", projectService.findById(projectId));
        model.addAttribute("assemblies", assemblyService.findByProject(projectId));
        var items = itemService.search(projectId, search, assemblyId, supplierId, sort, direction);
        var transferred = transferActs.transferredByProject(projectId);
        if (model.getAttribute("engineeringFilters") instanceof ru.yurch.engflow.service.CalculatedConfigurationService.Filter filters) {
            var view = configurationService.engineering(itemService.findByProject(projectId), items, filters,
                    ((ru.yurch.engflow.model.Project) model.getAttribute("project")).getDesignation(), transferred);
            model.addAttribute("engineering", view);
            items = view.items();
        }
        model.addAttribute("items", items);
        model.addAttribute("suppliers", organizations.findSuppliers());
        model.addAttribute("transferred", transferred);
        model.addAttribute("draftActs", transferActs.findDraftsByProject(projectId));
        var procurementProgress = procurements.progressFor(items);
        model.addAttribute("procurementProgress", procurementProgress);
        model.addAttribute("plannedDeliveries", costs.plannedDeliveries(projectId, items, procurementProgress));
        model.addAttribute("parentTransferred",
                items.stream()
                        .collect(java.util.stream.Collectors.toMap(ru.yurch.engflow.model.ProjectItem::getId,
                                item -> item.getAllocations().stream().filter(allocation -> allocation.getProjectSubsection() != null)
                                        .map(allocation -> transferred.getOrDefault(allocation.getId(), java.math.BigDecimal.ZERO))
                                        .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add))));
        model.addAttribute("parentWorkshopTotal",
                items.stream()
                        .collect(java.util.stream.Collectors.toMap(ru.yurch.engflow.model.ProjectItem::getId,
                                item -> item.getAllocations().stream().filter(allocation -> allocation.getProjectSubsection() != null)
                                        .map(ru.yurch.engflow.model.ProjectItemAllocation::getQuantity)
                                        .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add))));
        model.addAttribute("remaining",
                items.stream().flatMap(item -> item.getAllocations().stream())
                        .collect(java.util.stream.Collectors.toMap(ru.yurch.engflow.model.ProjectItemAllocation::getId,
                                allocation -> allocation.getQuantity()
                                        .subtract(transferred.getOrDefault(allocation.getId(), java.math.BigDecimal.ZERO))
                                        .max(java.math.BigDecimal.ZERO))));
        model.addAttribute("search", search);
        model.addAttribute("assemblyId", assemblyId);
        model.addAttribute("supplierId", supplierId);
        model.addAttribute("createSupplierId", createSupplierId);
        model.addAttribute("sort", sort);
        model.addAttribute("direction", direction);
        return "project-items/configuration";
    }

    @PostMapping("/cost")
    public String calculateCost(
            @PathVariable Long projectId,
            @RequestParam(required = false) java.util.List<Long> itemIds,
            Model model) {
        if (model.getAttribute("engineeringFilters") == null) {
            var filter = new ru.yurch.engflow.service.CalculatedConfigurationService.Filter(
                    null, null, null, null, null, null, null, null, "name", "asc");
            model.addAttribute("engineeringFilters", filter);
            model.addAttribute("filters", filter);
        }
        model.addAttribute("selectedCostItemIds", itemIds == null ? java.util.List.of() : itemIds);
        try {
            model.addAttribute("costCalculation", costs.forLines(projectId, java.util.List.of(), itemIds));
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            model.addAttribute("errorMessage", exception.getMessage());
        }
        return configuration(projectId, null, null, null, null, "name", "asc", model);
    }
}
