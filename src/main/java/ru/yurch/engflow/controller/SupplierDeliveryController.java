package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.service.ProcurementLineProgress;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.SupplierDeliveryService;

@Controller
@RequestMapping("/projects/{projectId}/procurements/{procurementId}/deliveries")
public class SupplierDeliveryController {

    private final SupplierDeliveryService service;
    private final ProcurementService procurements;

    public SupplierDeliveryController(SupplierDeliveryService service, ProcurementService procurements) {
        this.service = service;
        this.procurements = procurements;
    }

    @GetMapping("/new")
    public String createForm(@PathVariable Long projectId, @PathVariable Long procurementId, Model model) {
        model.addAttribute("delivery", service.prepare(projectId, procurementId));
        formData(projectId, procurementId, "Новый приход", model);
        return "supplier-deliveries/form";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @ModelAttribute SupplierDelivery delivery,
            Model model,
            RedirectAttributes redirect) {
        try {
            service.create(projectId, procurementId, delivery);
            redirect.addFlashAttribute("successMessage", "Приход зарегистрирован");
            return procurementRedirect(projectId, procurementId);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            model.addAttribute("delivery", delivery);
            model.addAttribute("errorMessage", exception.getMessage());
            formData(projectId, procurementId, "Новый приход", model);
            return "supplier-deliveries/form";
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            Model model) {
        model.addAttribute("delivery", service.prepareForEdit(projectId, procurementId, id));
        formData(projectId, procurementId, "Редактирование прихода", model);
        return "supplier-deliveries/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @ModelAttribute SupplierDelivery delivery,
            Model model,
            RedirectAttributes redirect) {
        try {
            service.update(projectId, procurementId, id, delivery);
            redirect.addFlashAttribute("successMessage", "Приход обновлен");
            return procurementRedirect(projectId, procurementId);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            delivery.setId(id);
            model.addAttribute("delivery", delivery);
            model.addAttribute("errorMessage", exception.getMessage());
            formData(projectId, procurementId, "Редактирование прихода", model);
            return "supplier-deliveries/form";
        }
    }

    @PostMapping("/{id}/delete")
    public String delete(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            RedirectAttributes redirect) {
        service.delete(projectId, procurementId, id);
        redirect.addFlashAttribute("successMessage", "Приход удален");
        return procurementRedirect(projectId, procurementId);
    }

    private void formData(Long projectId, Long procurementId, String title, Model model) {
        List<ProcurementLine> lines = procurements.lines(procurementId);
        Map<Long, ProcurementLineProgress> progress = new LinkedHashMap<>();
        Map<Long, BigDecimal> maximum = new LinkedHashMap<>();
        SupplierDelivery delivery = (SupplierDelivery) model.asMap().get("delivery");
        for (ProcurementLine line : lines) {
            ProcurementLineProgress lineProgress = service.progress(line);
            progress.put(line.getId(), lineProgress);
            BigDecimal ownQuantity = quantityInForm(delivery, line.getId());
            maximum.put(line.getId(), lineProgress.remainingToReceive().add(ownQuantity));
        }
        model.addAttribute("project", procurements.find(projectId, procurementId).getProject());
        model.addAttribute("procurement", procurements.find(projectId, procurementId));
        model.addAttribute("procurementLines", lines);
        model.addAttribute("lineProgress", progress);
        model.addAttribute("lineMaximum", maximum);
        model.addAttribute("pageTitle", title);
    }

    private BigDecimal quantityInForm(SupplierDelivery delivery, Long procurementLineId) {
        if (delivery == null || delivery.getLines() == null) {
            return BigDecimal.ZERO;
        }
        return delivery.getLines().stream()
                .filter(line -> line.getProcurementLine() != null
                        && procurementLineId.equals(line.getProcurementLine().getId()))
                .map(line -> line.getQuantity() == null ? BigDecimal.ZERO : line.getQuantity())
                .findFirst()
                .orElse(BigDecimal.ZERO);
    }

    private String procurementRedirect(Long projectId, Long procurementId) {
        return "redirect:/projects/" + projectId + "/procurements/" + procurementId;
    }
}
