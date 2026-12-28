package ru.yurch.engflow.controller;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import ru.yurch.engflow.service.InvoiceLineBatch;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.server.ResponseStatusException;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.model.DeliveryTermType;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.CurrencySupport;
import ru.yurch.engflow.service.SupplierInvoiceService;

@Controller
@RequestMapping("/projects/{projectId}/procurements/{procurementId}/invoices")
public class SupplierInvoiceController {

    private final ru.yurch.engflow.service.SupplierDeliveryService receipts;

    private final SupplierInvoiceService service;
    private final ProcurementService procurements;

    public SupplierInvoiceController(
            SupplierInvoiceService service,
            ProcurementService procurements,
            ru.yurch.engflow.service.SupplierDeliveryService receipts) {
        this.receipts = receipts;
        this.service = service;
        this.procurements = procurements;
    }

    @GetMapping("/new")
    public String createForm(@PathVariable Long projectId, @PathVariable Long procurementId, Model model) {
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setInvoiceDate(LocalDate.now());
        invoice.setCurrencyCode(CurrencySupport.DEFAULT_CODE);
        model.addAttribute("invoice", invoice);
        formData(projectId, procurementId, "Новый счет", model);
        return "supplier-invoices/form";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @ModelAttribute("invoice") SupplierInvoice invoice,
            BindingResult binding,
            @RequestParam(required = false) MultipartFile file,
            Model model,
            RedirectAttributes redirect) {
        try {
            if (binding.hasErrors()) {
                throw new IllegalArgumentException("Проверьте реквизиты счёта: дату и формат курса");
            }
            SupplierInvoice saved = service.create(projectId, procurementId, invoice, file);
            redirect.addFlashAttribute("successMessage", "Счет добавлен");
            return redirect(projectId, procurementId, saved.getId());
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            model.addAttribute("errorMessage", exception.getMessage());
            model.addAttribute("invoice", invoice);
            formData(projectId, procurementId, "Новый счет", model);
            return "supplier-invoices/form";
        }
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long projectId, @PathVariable Long procurementId, @PathVariable Long id, Model model) {
        SupplierInvoice invoice = service.find(projectId, procurementId, id);
        var procurement = procurements.find(projectId, procurementId);
        model.addAttribute("project", procurement.getProject());
        model.addAttribute("procurement", procurement);
        model.addAttribute("invoice", invoice);
        model.addAttribute("paymentControl", service.paymentControl(id));
        var visible = service.lines(id, procurementId);
        model.addAttribute("invoiceLines", visible);
        model.addAttribute("invoiceLinesRevision", InvoiceLineBatch.revision(invoice, procurementId, visible));
        model.addAttribute("maxInvoiceQuantities", service.maxInvoiceQuantities(procurementId, visible));
        model.addAttribute("positions", receipts.positions(id, procurementId, null));
        model.addAttribute("deliveries",
                receipts.history(id).stream().filter(d -> procurementId.equals(d.getProcurement().getId())).toList());
        model.addAttribute("scope", procurementId);
        model.addAttribute("invoiceSummary", service.invoiceSummary(id));
        model.addAttribute("invoiceProjects", service.projectsForInvoices(java.util.List.of(invoice)).get(invoice.getId()));
        var availableLines = service.availableProcurementLines(projectId, procurementId, id);
        model.addAttribute("procurementLines", availableLines);
        model.addAttribute("remainingToInvoice", service.remainingToInvoice(availableLines));
        model.addAttribute("newLine", new SupplierInvoiceLine());
        model.addAttribute("deliveryTermTypes", DeliveryTermType.values());
        return "supplier-invoices/details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long projectId, @PathVariable Long procurementId, @PathVariable Long id, Model model) {
        model.addAttribute("invoice", service.find(projectId, procurementId, id));
        formData(projectId, procurementId, "Редактирование счета", model);
        return "supplier-invoices/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @ModelAttribute("invoice") SupplierInvoice invoice,
            BindingResult binding,
            @RequestParam(required = false) MultipartFile file,
            Model model,
            RedirectAttributes redirect) {
        try {
            if (binding.hasErrors()) {
                throw new IllegalArgumentException("Проверьте реквизиты счёта: дату и формат курса");
            }
            service.update(projectId, procurementId, id, invoice, file);
            redirect.addFlashAttribute("successMessage", "Счет обновлен");
            return redirect(projectId, procurementId, id);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            invoice.setId(id);
            model.addAttribute("errorMessage", exception.getMessage());
            model.addAttribute("invoice", invoice);
            formData(projectId, procurementId, "Редактирование счета", model);
            return "supplier-invoices/form";
        }
    }

    @ResponseBody
    @PostMapping(value = "/{id}/lines/batch", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> saveLines(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @RequestBody InvoiceLineBatch.Form form) {
        try {
            service.saveLines(projectId, procurementId, id, form);
            return ResponseEntity.ok(Map.of("saved", true));
        } catch (InvoiceLineBatch.Invalid ex) {
            return ResponseEntity.status(422).body(Map.of("message", ex.getMessage(), "errors", ex.problems()));
        } catch (IllegalStateException ex) {
            return batchError(HttpStatus.CONFLICT, ex.getMessage());
        } catch (IllegalArgumentException ex) {
            return batchError(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        }
    }

    private ResponseEntity<?> batchError(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message, "errors", List.of(new InvoiceLineBatch.Problem(-1,
                "rows", message))));
    }

    @PostMapping("/{id}/lines")
    public String addLine(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @ModelAttribute SupplierInvoiceLine line,
            RedirectAttributes redirect) {
        try {
            service.addLine(projectId, procurementId, id, line);
            redirect.addFlashAttribute("successMessage", "Позиция добавлена в счет");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, procurementId, id);
    }

    @PostMapping("/{id}/lines/{lineId}/quantity")
    public String updateLineQuantity(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @PathVariable Long lineId,
            @RequestParam java.math.BigDecimal quantity,
            RedirectAttributes redirect) {
        try {
            service.updateLineQuantity(projectId, procurementId, id, lineId, quantity);
            redirect.addFlashAttribute("successMessage", "Количество в счете обновлено");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, procurementId, id);
    }

    @PostMapping("/{id}/lines/{lineId}")
    public String updateLine(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @PathVariable Long lineId,
            @ModelAttribute SupplierInvoiceLine line,
            RedirectAttributes redirect) {
        try {
            service.updateLine(projectId, procurementId, id, lineId, line);
            redirect.addFlashAttribute("successMessage", "Позиция счета обновлена");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, procurementId, id);
    }

    @PostMapping("/{id}/lines/{lineId}/delete")
    public String deleteLine(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @PathVariable Long lineId,
            RedirectAttributes redirect) {
        try {
            service.deleteLine(projectId, procurementId, id, lineId);
            redirect.addFlashAttribute("successMessage", "Позиция удалена из счета");
            return redirect(projectId, procurementId, id);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return redirect(projectId, procurementId, id);
        }
    }

    @PostMapping("/{id}/submit-payment")
    public String submit(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean confirmed,
            @RequestParam(defaultValue = "-1") long revision,
            RedirectAttributes redirect) {
        service.find(projectId, procurementId, id);
        if (!confirmed || revision < 0) {
            redirect.addFlashAttribute("errorMessage", "Подтвердите передачу в меню статуса счёта");
        } else {
            service.setPaymentSubmission(id, true, revision);
            redirect.addFlashAttribute("successMessage", "Счёт передан на оплату");
        }
        return redirect(projectId, procurementId, id);
    }

    @PostMapping("/{id}/delete")
    public String delete(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            RedirectAttributes redirect) {
        try {
            service.unlink(projectId, procurementId, id);
            redirect.addFlashAttribute("successMessage", "Строки счета убраны из закупки; сам счет и его файл сохранены");
            return "redirect:/projects/" + projectId + "/procurements/" + procurementId;
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return redirect(projectId, procurementId, id);
        }
    }

    @PostMapping("/{id}/file/delete")
    public String deleteFile(
            @PathVariable Long projectId,
            @PathVariable Long procurementId,
            @PathVariable Long id,
            RedirectAttributes redirect) {
        service.deleteFile(projectId, procurementId, id);
        redirect.addFlashAttribute("successMessage", "Файл счета удален");
        return redirect(projectId, procurementId, id);
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> file(@PathVariable Long projectId, @PathVariable Long procurementId, @PathVariable Long id) {
        SupplierInvoice invoice = service.find(projectId, procurementId, id);
        Resource resource;
        try {
            resource = service.file(id);
        } catch (SupplierInvoiceService.InvoiceFileMissingException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
        MediaType type = invoice.getFileContentType() == null
                ? MediaType.APPLICATION_OCTET_STREAM
                : MediaType.parseMediaType(invoice.getFileContentType());
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(invoice.getFileOriginalName(), StandardCharsets.UTF_8).build().toString())
                .body(resource);
    }

    private void formData(Long projectId, Long procurementId, String title, Model model) {
        model.addAttribute("procurement", procurements.find(projectId, procurementId));
        model.addAttribute("project", procurements.find(projectId, procurementId).getProject());
        model.addAttribute("pageTitle", title);
        model.addAttribute("currencies", CurrencySupport.uiOptions());
        SupplierInvoice invoice = (SupplierInvoice) model.getAttribute("invoice");
        model.addAttribute("invoiceHasPrices", invoice != null && invoice.getId() != null
                && service.lines(invoice.getId()).stream().anyMatch(line -> line.getUnitPrice() != null));
    }

    private String redirect(Long projectId, Long procurementId, Long id) {
        return "redirect:/projects/" + projectId + "/procurements/" + procurementId + "/invoices/" + id;
    }
}
