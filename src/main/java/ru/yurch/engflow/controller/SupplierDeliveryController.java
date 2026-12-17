package ru.yurch.engflow.controller;

import java.time.LocalDate;
import java.util.HashMap;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.service.SupplierDeliveryService;

@Controller
public class SupplierDeliveryController {

    private static final String CREATE = "/invoices/{invoiceId}/deliveries";
    private static final String ENTRY = "/projects/{projectId}/procurements/{procurementId}/deliveries/{id}";
    private final SupplierDeliveryService service;

    public SupplierDeliveryController(SupplierDeliveryService service) {
        this.service = service;
    }

    @InitBinder("delivery")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("receivedDate", "notes", "revision", "lines[*].supplierInvoiceLine.id", "lines[*].quantity");
        binder.setAutoGrowCollectionLimit(5000);
    }

    @GetMapping(CREATE + "/new")
    public String start(@PathVariable Long invoiceId, @RequestParam(required = false) Long procurementId, Model model) {
        var input = new SupplierDelivery();
        input.setReceivedDate(LocalDate.now());
        return form(invoiceId, procurementId, null, input, model);
    }

    @PostMapping(CREATE)
    public String create(
            @PathVariable Long invoiceId,
            @RequestParam(required = false) Long procurementId,
            @ModelAttribute("delivery") SupplierDelivery input,
            BindingResult errors,
            Model model) {
        try {
            check(errors);
            service.create(invoiceId, procurementId, input);
            return "redirect:/invoices/" + invoiceId;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            model.addAttribute("errorMessage", ex.getMessage());
            return form(invoiceId, procurementId, null, input, model);
        }
    }

    @GetMapping(ENTRY + "/edit")
    public String edit(@PathVariable Long projectId, @PathVariable Long procurementId, @PathVariable Long id, Model model) {
        var current = service.find(projectId, procurementId, id);
        return form(null, procurementId, current, current, model);
    }

    @PostMapping(ENTRY)
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @ModelAttribute("delivery") SupplierDelivery input,
            BindingResult errors,
            Model model,
            RedirectAttributes flash) {
        try {
            check(errors);
            service.update(projectId, procurementId, id, input);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            try {
                var current = service.find(projectId, procurementId, id);
                model.addAttribute("errorMessage", ex.getMessage());
                return form(null, procurementId, current, input, model);
            } catch (IllegalArgumentException missing) {
                flash.addFlashAttribute("errorMessage", missing.getMessage());
            }
        }
        return "redirect:/projects/" + projectId + "/procurements/" + procurementId;
    }

    @PostMapping(ENTRY + "/delete")
    public String delete(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @RequestParam Long revision,
            RedirectAttributes flash) {
        try {
            service.delete(projectId, procurementId, id, revision);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            flash.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/projects/" + projectId + "/procurements/" + procurementId;
    }

    private void check(BindingResult errors) {
        if (errors.hasErrors()) {
            throw new IllegalArgumentException("Проверьте дату и числовые значения");
        }
    }

    private String form(Long invoiceId, Long scope, SupplierDelivery current, SupplierDelivery input, Model model) {
        var positions = service.positions(invoiceId, scope, current);
        if (positions.isEmpty()) {
            return "redirect:/invoices";
        }
        var values = new HashMap<Long, java.math.BigDecimal>();
        for (var row : input.getLines()) {
            if (row != null && row.getSupplierInvoiceLine() != null) {
                values.put(row.getSupplierInvoiceLine().getId(), row.getQuantity());
            }
        }
        model.addAttribute("delivery", input);
        model.addAttribute("current", current);
        model.addAttribute("scope", scope);
        model.addAttribute("values", values);
        model.addAttribute("positions", positions);
        model.addAttribute("available", current != null || positions.stream().anyMatch(p -> p.maximum().signum() > 0));
        model.addAttribute("invoice", positions.getFirst().line().getSupplierInvoice());
        return "supplier-deliveries/form";
    }
}
