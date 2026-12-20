package ru.yurch.engflow.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.service.ContractDemandService;
import ru.yurch.engflow.service.ContractService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectService;

@Controller
@RequestMapping("/projects/{projectId}/contracts")
public class ContractController {

    private final ContractService contracts;
    private final ContractDemandService demand;
    private final ProjectService projects;
    private final OrganizationService organizations;
    private final AccessService access;

    public ContractController(
            ContractService contracts,
            ContractDemandService demand,
            ProjectService projects,
            OrganizationService organizations,
            AccessService access) {
        this.contracts = contracts;
        this.demand = demand;
        this.projects = projects;
        this.organizations = organizations;
        this.access = access;
    }

    public record Input(String number, LocalDate contractDate, Long customerId, String notes, Integer quantity, LocalDate dueDate,
            Long contractId, Long revision) {

        ContractService.Header header() {
            return new ContractService.Header(number, contractDate, customerId, notes);
        }

        ContractService.Terms terms() {
            return new ContractService.Terms(quantity, dueDate);
        }
    }

    @ModelAttribute("project")
    Project project(@PathVariable Long projectId) {
        return projects.findById(projectId);
    }

    @GetMapping
    public String list(@PathVariable Long projectId, Model model) {
        model.addAttribute("rows", contracts.forProject(projectId));
        if (access.project(projectId)) {
            model.addAttribute("customers", organizations.findCustomers());
            model.addAttribute("candidates", contracts.candidates(projectId));
        }
        return "contracts/list";
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long projectId, @PathVariable Long id, Model model) {
        contracts.details(projectId, id);
        return "redirect:/contracts/" + id;
    }

    @GetMapping("/demand")
    public String demand(@PathVariable Long projectId, @RequestParam(required = false) Set<Long> ids, Model model) {
        var drafts = contracts.forProject(projectId).stream().filter(l -> l.getStatus() == ContractStatus.DRAFT).toList();
        var selected = ids == null ? drafts.stream().map(l -> l.getContract().getId()).collect(Collectors.toSet()) : ids;
        var rows = drafts.stream().filter(l -> selected.contains(l.getContract().getId())).toList();
        if (rows.size() != selected.size()) {
            throw new IllegalArgumentException("Выберите черновики этого проекта");
        }
        model.addAttribute("rows", drafts);
        model.addAttribute("selected", selected);
        model.addAttribute("demand", demand.calculate(rows, ContractStatus.DRAFT));
        return "contracts/demand";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @ModelAttribute("input") Input input,
            BindingResult errors,
            RedirectAttributes flash) {
        return submit(projectId, null, "create", input, errors, flash);
    }

    @PostMapping("/attach")
    public String attach(
            @PathVariable Long projectId,
            @ModelAttribute("input") Input input,
            BindingResult errors,
            RedirectAttributes flash) {
        return submit(projectId, null, "attach", input, errors, flash);
    }

    @PostMapping("/{id}/header")
    public String header(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @ModelAttribute("input") Input input,
            BindingResult errors,
            RedirectAttributes flash) {
        return submit(projectId, id, "header", input, errors, flash);
    }

    @PostMapping("/{id}/line")
    public String line(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @ModelAttribute("input") Input input,
            BindingResult errors,
            RedirectAttributes flash) {
        return submit(projectId, id, "line", input, errors, flash);
    }

    private String submit(Long projectId, Long id, String action, Input input, BindingResult errors, RedirectAttributes flash) {
        String list = "redirect:/projects/" + projectId + "/contracts";
        try {
            if (errors.hasErrors()) {
                throw new IllegalArgumentException("Проверьте даты и целое количество установок");
            }
            switch (action) {
                case "create" -> id = contracts.create(projectId, input.header(), input.terms());
                case "attach" -> {
                    if (input.contractId() == null) {
                        throw new IllegalArgumentException("Выберите договор");
                    }
                    contracts.attach(projectId, input.contractId(), input.terms());
                    id = input.contractId();
                }
                case "header" -> contracts.change(projectId, id, input.revision(), input.header());
                case "line" -> contracts.revise(projectId, id, input.revision(), input.terms());
                default -> throw new IllegalArgumentException("Неизвестное действие");
            }
        } catch (IllegalArgumentException | DataIntegrityViolationException ex) {
            flash.addFlashAttribute("errorMessage", ex instanceof DataIntegrityViolationException
                    ? "Проверьте номер договора у заказчика и повторное добавление проекта"
                    : ex.getMessage());
            flash.addFlashAttribute("failed", action);
            flash.addFlashAttribute("input", input);
        }
        return id == null ? list : list + "/" + id;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long projectId, @PathVariable Long id, @RequestParam Long revision) {
        contracts.delete(projectId, id, revision);
        return "redirect:/projects/" + projectId + "/contracts";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException error, RedirectAttributes flash) {
        flash.addFlashAttribute("errorMessage", error.getMessage());
        return "redirect:/projects";
    }
}
