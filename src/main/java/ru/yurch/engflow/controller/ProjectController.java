package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.util.Map;
import ru.yurch.engflow.service.ContractService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectStatus;
import ru.yurch.engflow.service.DuplicateProjectDesignationException;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectItemService;
import ru.yurch.engflow.service.ProjectService;

@Controller
@RequestMapping("/projects")
public class ProjectController {

    private final ru.yurch.engflow.security.AccessService access;
    private final ru.yurch.engflow.security.UserAdministrationService users;
    private final ContractService contracts;

    public record ContractForm(java.util.List<ContractService.Edit> edits) {
    }

    @org.springframework.web.bind.annotation.InitBinder("project")
    void restrict(org.springframework.web.bind.WebDataBinder binder) {
        binder.setDisallowedFields("customer*", "responsibleEngineers*", "quantity", "id");
    }

    private final ProjectService projectService;
    private final OrganizationService organizationService;
    private final ProjectItemService projectItemService;
    private final ru.yurch.engflow.service.DashboardService dashboard;
    private final ru.yurch.engflow.service.ProjectCostCalculationService costs;

    public ProjectController(
            ContractService contracts,
            ru.yurch.engflow.security.AccessService access,
            ru.yurch.engflow.security.UserAdministrationService users,
            ProjectService projectService,
            OrganizationService organizationService,
            ProjectItemService projectItemService,
            ru.yurch.engflow.service.DashboardService dashboard,
            ru.yurch.engflow.service.ProjectCostCalculationService costs) {
        this.contracts = contracts;
        this.access = access;
        this.users = users;
        this.projectService = projectService;
        this.organizationService = organizationService;
        this.projectItemService = projectItemService;
        this.dashboard = dashboard;
        this.costs = costs;
    }

    @ModelAttribute
    public void formReferenceData(Model model, @PathVariable(required = false) Long id) {
        var rows = contracts.all();
        model.addAttribute("contractRows", rows);
        model.addAttribute("summaries", contracts.summaries(rows));
        model.addAttribute("memberCounts", rows.stream().collect(java.util.stream.Collectors.groupingBy(
                l -> l.getContract().getId(), java.util.stream.Collectors.counting())));
        model.addAttribute("frozen", rows.stream().filter(l -> l.getStatus() != ru.yurch.engflow.model.ContractStatus.DRAFT)
                .map(l -> l.getContract().getId()).collect(java.util.stream.Collectors.toSet()));
        model.addAttribute("members", rows.stream().collect(java.util.stream.Collectors.groupingBy(l -> l.getContract().getId(),
                java.util.stream.Collectors.mapping(l -> l.getProject().getDesignation(), java.util.stream.Collectors.joining(", ")))));
        model.addAttribute("candidates", contracts.candidates(id == null ? -1L : id));
        model.addAttribute("links", rows.stream().filter(l -> l.getProject().getId().equals(id)).toList());
        model.addAttribute("engineerCandidates", access.admin() ? users.engineers() : java.util.List.of());
        model.addAttribute("statuses", ProjectStatus.values());
        model.addAttribute("organizations", organizationService.findCustomers());
        model.addAttribute("availableBaseProjects", projectService.findAll());
    }

    @GetMapping
    public String list(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Boolean mine,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String view,
            @ModelAttribute(value = "contractRows", binding = false) java.util.List<ru.yurch.engflow.model.ContractLine> contractRows,
            Model model) {
        boolean onlyMine = mine == null ? access.lead() && !access.admin() : mine;
        var projects = projectService.findAll().stream()
                .filter(p -> !onlyMine || p.getResponsibleEngineers().stream().anyMatch(u -> u.getId().equals(access.userId())))
                .toList();
        model.addAttribute("mine", onlyMine);
        model.addAttribute("projects", projects);
        boolean contractView = "contracts".equals(view);
        model.addAttribute("contractView", contractView);
        var projectCosts = costs.forProjects(projects.stream().map(Project::getId).toList());
        model.addAttribute("projectCosts", projectCosts);
        Map<Long, ru.yurch.engflow.service.ProjectCostCalculation.ContractCost> contractCosts = new java.util.LinkedHashMap<>();
        projectCosts.values().forEach(summary -> summary.contracts().forEach(cost -> {
            contractCosts.put(cost.contractLineId(), cost);
        }));
        model.addAttribute("contractCosts", contractCosts);
        if (contractView) {
            var ids = projects.stream().map(Project::getId).collect(java.util.stream.Collectors.toSet());
            var rows = contractRows.stream().filter(line -> ids.contains(line.getProject().getId())).toList();
            model.addAttribute("registry", rows.stream().collect(java.util.stream.Collectors.groupingBy(
                    ru.yurch.engflow.model.ContractLine::getContract, java.util.LinkedHashMap::new, java.util.stream.Collectors.toList())));
        } else {
            var coverage = dashboard.registryCoverage(projects.stream().map(Project::getId).toList());
            model.addAttribute("coverage", coverage.projects());
            model.addAttribute("contractCoverage", coverage.contractLines());
        }
        return "projects/list";
    }

    @GetMapping("/new")
    public String createForm(Model model) {
        model.addAttribute("project", new Project());
        model.addAttribute("pageTitle", "Новый проект");
        return "projects/form";
    }

    @PostMapping
    public String create(
            @Valid @ModelAttribute Project project,
            BindingResult bindingResult,
            @ModelAttribute ContractForm changes,
            Model model,
            RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        }
        try {
            Project savedProject = contracts.saveProject(null, project, changes.edits());
            redirectAttributes.addFlashAttribute("successMessage", "Проект создан");
            return "redirect:/projects/" + savedProject.getId();
        } catch (DuplicateProjectDesignationException | DataIntegrityViolationException exception) {
            bindingResult.rejectValue("designation", "duplicate", "Проект с таким обозначением уже существует");
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        } catch (IllegalArgumentException exception) {
            model.addAttribute("contractError", exception.getMessage());
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        }
    }

    @GetMapping("/{id}")
    public String details(
            @PathVariable Long id,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long contractLineId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String contractLineIds,
            Model model) {
        if (contractLineId != null || contractLineIds != null) {
            var active = ContractContext.active(contracts.forProject(id));
            String ids = contractLineIds != null ? contractLineIds : contractLineId.toString();
            ContractContext.populate(model, active, ContractContext.select(active, ids), true);
        }
        model.addAttribute("project", projectService.findById(id));
        var summary = costs.forProjects(java.util.List.of(id)).get(id);
        model.addAttribute("preliminaryCost", summary == null ? null : summary.unallocated());
        var items = projectItemService.findByProject(id);
        model.addAttribute("configurationCount", items.size());
        model.addAttribute("configurationPreview", items.stream().limit(5).toList());
        model.addAttribute("configurationUpdatedAt", projectItemService.lastConfigurationChange(id));
        return "projects/details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        Project current = projectService.findById(id);
        current.setResponsibleEngineerIds(current.getResponsibleEngineers().stream().map(ru.yurch.engflow.model.AppUser::getId)
                .collect(java.util.stream.Collectors.toSet()));
        var engineers = new java.util.LinkedHashMap<Long, ru.yurch.engflow.model.AppUser>();
        users.engineers().forEach(u -> engineers.put(u.getId(), u));
        current.getResponsibleEngineers().forEach(u -> engineers.put(u.getId(), u));
        model.addAttribute("engineerCandidates", access.admin() ? engineers.values() : java.util.List.of());
        model.addAttribute("project", current);
        var choices = new java.util.ArrayList<>(organizationService.findCustomers());
        if (current.getCustomer() != null && choices.stream().noneMatch(o -> o.getId().equals(current.getCustomer().getId()))) {
            choices.add(current.getCustomer());
        }
        model.addAttribute("organizations", choices);
        model.addAttribute("pageTitle", "Редактирование проекта");
        return "projects/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long id,
            @Valid @ModelAttribute Project project,
            BindingResult bindingResult,
            @ModelAttribute ContractForm changes,
            Model model,
            RedirectAttributes redirectAttributes) {
        var current = projectService.findById(id);
        var choices = new java.util.ArrayList<>(organizationService.findCustomers());
        if (current.getCustomer() != null && choices.stream().noneMatch(o -> o.getId().equals(current.getCustomer().getId()))) {
            choices.add(current.getCustomer());
        }
        model.addAttribute("organizations", choices);
        if (bindingResult.hasErrors()) {
            project.setId(id);
            model.addAttribute("pageTitle", "Редактирование проекта");
            return "projects/form";
        }
        try {
            contracts.saveProject(id, project, changes.edits());
            redirectAttributes.addFlashAttribute("successMessage", "Проект обновлен");
            return "redirect:/projects/" + id;
        } catch (DuplicateProjectDesignationException | DataIntegrityViolationException exception) {
            project.setId(id);
            bindingResult.rejectValue("designation", "duplicate", "Проект с таким обозначением уже существует");
            model.addAttribute("pageTitle", "Редактирование проекта");
            return "projects/form";
        } catch (IllegalArgumentException exception) {
            project.setId(id);
            model.addAttribute("contractError", exception.getMessage());
            model.addAttribute("pageTitle", "Редактирование проекта");
            return "projects/form";
        }
    }
}
