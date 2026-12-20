package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.LaserCuttingItem;
import ru.yurch.engflow.model.LaserCuttingOrder;
import ru.yurch.engflow.model.LaserCuttingStatus;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.service.LaserCuttingService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectService;

@Controller
@RequestMapping("/projects/{projectId}/laser-cutting")
public class LaserCuttingController {

    private final LaserCuttingService service;
    private final ProjectService projects;
    private final OrganizationService organizations;
    private final ru.yurch.engflow.service.TransferActService transferActs;

    public LaserCuttingController(
            LaserCuttingService service,
            ProjectService projects,
            OrganizationService organizations,
            ru.yurch.engflow.service.TransferActService transferActs) {
        this.service = service;
        this.projects = projects;
        this.organizations = organizations;
        this.transferActs = transferActs;
    }

    @GetMapping
    public String list(@PathVariable Long projectId, Model model) {
        model.addAttribute("project", projects.findById(projectId));
        model.addAttribute("orders", service.findByProject(projectId).stream().filter(
                doc -> ContractContext.includes(model, doc.getContractLineId()))
                .toList());
        return "laser-cutting/list";
    }

    @GetMapping("/new")
    public String createForm(@PathVariable Long projectId, Model model) {
        LaserCuttingOrder order = new LaserCuttingOrder();
        Project project = projects.findById(projectId);
        order.setProject(project);
        order.setManufacturerOrganization(new ru.yurch.engflow.model.Organization());
        order.getItems().add(new LaserCuttingItem());
        model.addAttribute("order", order);
        formData(model, false);
        return "laser-cutting/form";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @Valid @ModelAttribute("order") LaserCuttingOrder order,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        order.setProject(projects.findById(projectId));
        if (result.hasErrors()) {
            formData(model, false);
            return "laser-cutting/form";
        }
        try {
            LaserCuttingOrder saved = service.create(order);
            redirect.addFlashAttribute("successMessage", "Заказ лазерной резки создан");
            return "redirect:/projects/" + projectId + "/laser-cutting/" + saved.getId();
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("order", exception.getMessage());
            formData(model, false);
            return "laser-cutting/form";
        }
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long projectId, @PathVariable Long id, Model model) {
        LaserCuttingOrder order = requireProject(projectId, id);
        model.addAttribute("order", order);
        model.addAttribute("remaining", order.getItems().stream().collect(java.util.stream.Collectors.toMap(
                LaserCuttingItem::getId, service::remaining)));
        model.addAttribute("draftActs", transferActs.findDraftsByProject(projectId).stream()
                .filter(a -> a.getContractLineId().equals(order.getContractLineId())).toList());
        return "laser-cutting/details";
    }

    @GetMapping("/{id}/edit")
    public String edit(@PathVariable Long projectId, @PathVariable Long id, Model model) {
        model.addAttribute("order", requireProject(projectId, id));
        formData(model, true);
        return "laser-cutting/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @Valid @ModelAttribute("order") LaserCuttingOrder order,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        order.setProject(projects.findById(projectId));
        if (result.hasErrors()) {
            formData(model, true);
            return "laser-cutting/form";
        }
        try {
            service.update(id, order);
            redirect.addFlashAttribute("successMessage", "Заказ обновлен");
            return "redirect:/projects/" + projectId + "/laser-cutting/" + id;
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("order", exception.getMessage());
            formData(model, true);
            return "laser-cutting/form";
        }
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long projectId, @PathVariable Long id, RedirectAttributes redirect) {
        try {
            requireProject(projectId, id);
            service.delete(id);
            redirect.addFlashAttribute("successMessage", "Заказ удален");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/projects/" + projectId + "/laser-cutting";
    }

    @PostMapping("/delete-selected")
    public String deleteSelected(
            @PathVariable Long projectId,
            @RequestParam(required = false) List<Long> orderIds,
            RedirectAttributes redirect) {
        try {
            service.deleteSelected(projectId, orderIds);
            redirect.addFlashAttribute("successMessage", "Выбранные заказы удалены");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/projects/" + projectId + "/laser-cutting";
    }

    private LaserCuttingOrder requireProject(Long projectId, Long id) {
        LaserCuttingOrder order = service.findById(id);
        if (!order.getProject().getId().equals(projectId)) {
            throw new IllegalArgumentException("Заказ не принадлежит проекту");
        }
        return order;
    }

    private void formData(Model model, boolean editing) {
        LaserCuttingOrder order = (LaserCuttingOrder) model.getAttribute("order");
        model.addAttribute("organizations", organizations.choices(order == null ? null : order.getManufacturerOrganization()));
        model.addAttribute("statuses", LaserCuttingStatus.values());
        model.addAttribute("editing", editing);
    }
}
