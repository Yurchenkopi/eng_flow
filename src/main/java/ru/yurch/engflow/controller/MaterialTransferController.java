package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import ru.yurch.engflow.model.MaterialTransfer;
import ru.yurch.engflow.model.MaterialTransferItem;
import ru.yurch.engflow.service.FileStorageService;
import ru.yurch.engflow.service.MaterialTransferService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectService;

@Controller
@RequestMapping("/material-transfers")
public class MaterialTransferController {

    private final MaterialTransferService service;
    private final ProjectService projects;
    private final OrganizationService organizations;
    private final FileStorageService storage;

    public MaterialTransferController(
            MaterialTransferService service,
            ProjectService projects,
            OrganizationService organizations,
            FileStorageService storage) {
        this.service = service;
        this.projects = projects;
        this.organizations = organizations;
        this.storage = storage;
    }

    @GetMapping("/new")
    public String createForm(
            @RequestParam Long projectId,
            @RequestParam(required = false) Long contractLineId,
            @RequestParam(required = false) List<Long> itemIds,
            Model model,
            RedirectAttributes redirect) {
        try {
            MaterialTransfer transfer = service.prepare(projectId, itemIds, contractLineId);
            model.addAttribute("materialTransfer", transfer);
            formData(transfer, false, model);
            return "material-transfers/form";
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return "redirect:/projects/" + projectId + "/configuration";
        }
    }

    @PostMapping
    public String create(
            @Valid @ModelAttribute MaterialTransfer materialTransfer,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            formData(materialTransfer, false, model);
            return "material-transfers/form";
        }
        try {
            MaterialTransfer saved = service.create(materialTransfer);
            redirect.addFlashAttribute("successMessage", "Накладная создана");
            return "redirect:/material-transfers/" + saved.getId();
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("transfer", exception.getMessage());
            formData(materialTransfer, false, model);
            return "material-transfers/form";
        }
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long id, Model model) {
        model.addAttribute("transfer", service.findById(id));
        return "material-transfers/details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        MaterialTransfer transfer = service.prepareForEdit(id);
        model.addAttribute("materialTransfer", transfer);
        formData(transfer, true, model);
        return "material-transfers/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long id,
            @Valid @ModelAttribute MaterialTransfer materialTransfer,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            formData(materialTransfer, true, model);
            return "material-transfers/form";
        }
        try {
            service.update(id, materialTransfer);
            redirect.addFlashAttribute("successMessage", "Накладная и XLSX обновлены");
            return "redirect:/material-transfers/" + id;
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("transfer", exception.getMessage());
            formData(materialTransfer, true, model);
            return "material-transfers/form";
        }
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        MaterialTransfer transfer = service.findById(id);
        if (transfer.getExportStorageKey() == null) {
            throw new IllegalStateException("Снимок экспорта не сформирован");
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(transfer.getExportFileName(), StandardCharsets.UTF_8).build().toString())
                .body(storage.resource(transfer.getExportStorageKey()));
    }

    @GetMapping("/projects/{projectId}")
    public String list(@PathVariable Long projectId, Model model) {
        model.addAttribute("project", projects.findById(projectId));
        model.addAttribute("transfers", service.findByProject(projectId).stream().filter(
                doc -> ContractContext.includes(model, doc.getContractLineId()))
                .toList());
        return "material-transfers/list";
    }

    @PostMapping("/projects/{projectId}/delete-selected")
    public String deleteSelected(
            @PathVariable Long projectId,
            @RequestParam(required = false) List<Long> transferIds,
            RedirectAttributes redirect) {
        try {
            service.deleteSelected(projectId, transferIds);
            redirect.addFlashAttribute("successMessage", "Выбранные накладные удалены");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/material-transfers/projects/" + projectId;
    }

    @PostMapping("/{id}/items")
    public String addItem(@PathVariable Long id, @RequestParam Long projectItemId, RedirectAttributes redirect) {
        return itemAction(id, redirect, () -> service.addItem(id, projectItemId), "Позиция добавлена в накладную");
    }

    @PostMapping("/{id}/items/{itemId}/delete")
    public String removeItem(@PathVariable Long id, @PathVariable Long itemId, RedirectAttributes redirect) {
        return itemAction(id, redirect, () -> service.removeItem(id, itemId), "Позиция удалена из накладной");
    }

    private String itemAction(Long id, RedirectAttributes redirect, Runnable action, String message) {
        try {
            action.run();
            redirect.addFlashAttribute("successMessage", message);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/material-transfers/" + id + "/edit";
    }

    private void formData(MaterialTransfer transfer, boolean editing, Model model) {
        service.hydrateForForm(transfer);
        model.addAttribute("organizations", organizations.choices(transfer.getRecipientOrganization()));
        model.addAttribute("editing", editing);
        if (editing && transfer.getId() != null) {
            model.addAttribute("availableProjectItems", service.availableProjectItems(transfer.getId()));
        }
        Map<Long, BigDecimal> invoiceAvailable = new HashMap<>();
        if (transfer.getProject() != null && transfer.getProject().getId() != null) {
            for (MaterialTransferItem item : transfer.getItems()) {
                for (ru.yurch.engflow.model.MaterialTransferInvoiceAllocation allocation : item.getInvoiceAllocations()) {
                    if (allocation.getSupplierInvoiceLine() != null
                            && allocation.getSupplierInvoiceLine().getId() != null) {
                        Long lineId = allocation.getSupplierInvoiceLine().getId();
                        invoiceAvailable.put(lineId,
                                service.availableForInvoiceLine(lineId, editing ? transfer.getId() : null));
                    }
                }
            }
        }
        model.addAttribute("invoiceAvailable", invoiceAvailable);
    }
}
