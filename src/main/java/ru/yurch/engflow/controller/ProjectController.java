package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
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
    private final ProjectService projectService;
    private final OrganizationService organizationService;
    private final ProjectItemService projectItemService;

    public ProjectController(
            ru.yurch.engflow.security.AccessService access,
            ru.yurch.engflow.security.UserAdministrationService users,
            ProjectService projectService,
            OrganizationService organizationService,
            ProjectItemService projectItemService) {
        this.access = access;
        this.users = users;
        this.projectService = projectService;
        this.organizationService = organizationService;
        this.projectItemService = projectItemService;
    }

    @ModelAttribute
    public void formReferenceData(Model model) {
        model.addAttribute("engineerCandidates", access.admin() ? users.engineers() : java.util.List.of());
        model.addAttribute("statuses", ProjectStatus.values());
        model.addAttribute("organizations", organizationService.findCustomers());
        model.addAttribute("availableBaseProjects", projectService.findAll());
    }

    @GetMapping
    public String list(@org.springframework.web.bind.annotation.RequestParam(required = false) Boolean mine, Model model) {
        boolean onlyMine = mine == null ? access.lead() && !access.admin() : mine;
        model.addAttribute("mine", onlyMine);
        model.addAttribute("projects", projectService.findAll().stream()
                .filter(p -> !onlyMine || p.getResponsibleEngineers().stream().anyMatch(u -> u.getId().equals(access.userId()))).toList());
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
            Model model,
            RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        }
        try {
            Project savedProject = projectService.create(project);
            redirectAttributes.addFlashAttribute("successMessage", "Проект создан");
            return "redirect:/projects/" + savedProject.getId();
        } catch (DuplicateProjectDesignationException | DataIntegrityViolationException exception) {
            bindingResult.rejectValue("designation", "duplicate", "Проект с таким обозначением уже существует");
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        } catch (IllegalArgumentException exception) {
            bindingResult.rejectValue("customer", "archived", exception.getMessage());
            model.addAttribute("pageTitle", "Новый проект");
            return "projects/form";
        }
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long id, Model model) {
        model.addAttribute("project", projectService.findById(id));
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
            projectService.update(id, project);
            redirectAttributes.addFlashAttribute("successMessage", "Проект обновлен");
            return "redirect:/projects/" + id;
        } catch (DuplicateProjectDesignationException | DataIntegrityViolationException exception) {
            project.setId(id);
            bindingResult.rejectValue("designation", "duplicate", "Проект с таким обозначением уже существует");
            model.addAttribute("pageTitle", "Редактирование проекта");
            return "projects/form";
        } catch (IllegalArgumentException exception) {
            project.setId(id);
            bindingResult.rejectValue("customer", "archived", exception.getMessage());
            model.addAttribute("pageTitle", "Редактирование проекта");
            return "projects/form";
        }
    }
}
