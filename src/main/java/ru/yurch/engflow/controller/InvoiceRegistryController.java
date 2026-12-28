package ru.yurch.engflow.controller;

import java.nio.charset.StandardCharsets;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.service.CurrencySupport;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.SupplierInvoiceService;

@Controller
@RequestMapping("/invoices")
public class InvoiceRegistryController {

    private final ru.yurch.engflow.service.SupplierDeliveryService receipts;

    private final SupplierInvoiceService invoices;
    private final OrganizationService organizations;
    private final ProjectService projects;

    public InvoiceRegistryController(
            SupplierInvoiceService invoices,
            OrganizationService organizations,
            ProjectService projects,
            ru.yurch.engflow.service.SupplierDeliveryService receipts) {
        this.receipts = receipts;
        this.invoices = invoices;
        this.organizations = organizations;
        this.projects = projects;
    }

    @PostMapping("/{id}/payment-status")
    public String paymentStatus(
            @PathVariable Long id,
            @RequestParam boolean submitted,
            @RequestParam long revision,
            @RequestParam(defaultValue = "false") boolean confirmed,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long procurementId,
            RedirectAttributes redirect) {
        if (projectId != null && procurementId != null) {
            invoices.find(projectId, procurementId, id);
        }
        try {
            if (!confirmed) {
                throw new IllegalArgumentException("Подтвердите изменение статуса счёта");
            }
            invoices.setPaymentSubmission(id, submitted, revision);
            redirect.addFlashAttribute("successMessage", submitted
                    ? "Счёт передан на оплату"
                    : "Передача на оплату отменена. Ранее отправленное письмо не отозвано.");
        } catch (IllegalStateException | IllegalArgumentException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return projectId != null && procurementId != null
                ? "redirect:/projects/" + projectId + "/procurements/" + procurementId + "/invoices/" + id
                : redirect(id);
    }

    @PostMapping("/{id}/confirm-payment")
    public String confirmPayment(
            @PathVariable Long id,
            @RequestParam(required = false) java.time.LocalDate paidDate,
            RedirectAttributes redirect) {
        try {
            invoices.confirmPayment(id, paidDate);
            redirect.addFlashAttribute("successMessage", "Оплата счёта подтверждена");
        } catch (IllegalStateException | IllegalArgumentException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/accounting";
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ru.yurch.engflow.service.ContractService contracts;

    @GetMapping
    public String list(
            @RequestParam(defaultValue = "") String query,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(required = false) String contractLineIds,
            @RequestParam(defaultValue = "date") String sort,
            @RequestParam(defaultValue = "desc") String direction,
            Model model) {
        sort = java.util.Set.of("date", "number", "supplier").contains(sort) ? sort : "date";
        direction = "asc".equals(direction) ? "asc" : "desc";
        var result = invoices.search(query, supplierId, projectId, sort, direction);
        model.addAttribute("contractId", contractId);
        model.addAttribute("contracts", contracts.all().stream().map(l -> l.getContract()).distinct().toList());
        if (projectId != null || contractId != null || contractLineIds != null) {
            java.util.Set<Long> selected = null;
            if (contractLineIds != null) {
                var eligible = contracts.all().stream()
                        .filter(l -> projectId == null || projectId.equals(l.getProject().getId()))
                        .filter(l -> contractId == null || contractId.equals(l.getContract().getId())).toList();
                selected = ContractContext.select(eligible, contractLineIds).stream().map(l -> l.getId())
                        .collect(java.util.stream.Collectors.toSet());
                model.addAttribute("contractLineIds", contractLineIds);
            }
            var scope = invoices.scopedSummaries(result, projectId, contractId, selected);
            result = result.stream().filter(i -> scope.containsKey(i.getId())).toList();
            model.addAttribute("scoped", scope);
        }
        model.addAttribute("receivable", invoices.receivable(result, null));
        model.addAttribute("invoices", result);
        model.addAttribute("invoiceSummaries", invoices.invoiceSummaries(result));
        model.addAttribute("invoiceProjects", invoices.projectsForInvoices(result));
        model.addAttribute("suppliers", organizations.findSuppliers());
        model.addAttribute("projects", projects.findAll());
        model.addAttribute("query", query);
        model.addAttribute("supplierId", supplierId);
        model.addAttribute("projectId", projectId);
        model.addAttribute("sort", sort);
        model.addAttribute("direction", direction);
        return "supplier-invoices/list";
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long id, Model model) {
        SupplierInvoice invoice = invoices.find(id);
        model.addAttribute("invoice", invoice);
        model.addAttribute("paymentControl", invoices.paymentControl(id));
        model.addAttribute("positions", receipts.positions(id, null, null));
        model.addAttribute("deliveries", receipts.history(id));
        model.addAttribute("scope", null);
        model.addAttribute("invoiceSummary", invoices.invoiceSummary(id));
        model.addAttribute("projectGroups", invoices.projectGroups(id));
        model.addAttribute("fileAvailable", invoices.fileExists(invoice));
        return "supplier-invoices/global-details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        var invoice = invoices.find(id);
        model.addAttribute("invoice", invoice);
        model.addAttribute("currencies", CurrencySupport.uiOptions());
        model.addAttribute("invoiceHasPrices", invoices.lines(id).stream().anyMatch(line -> line.getUnitPrice() != null));
        return "supplier-invoices/global-form";
    }

    @PostMapping("/{id}")
    public String update(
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
            invoices.update(id, invoice, file);
            redirect.addFlashAttribute("successMessage", "Счет обновлен");
            return redirect(id);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            invoice.setId(id);
            invoice.setSupplier(invoices.find(id).getSupplier());
            model.addAttribute("invoice", invoice);
            model.addAttribute("currencies", CurrencySupport.uiOptions());
            model.addAttribute("invoiceHasPrices", invoices.lines(id).stream().anyMatch(line -> line.getUnitPrice() != null));
            model.addAttribute("errorMessage", exception.getMessage());
            return "supplier-invoices/global-form";
        }
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            invoices.delete(id);
            redirect.addFlashAttribute("successMessage", "Счет и его файл удалены");
            return "redirect:/invoices";
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return redirect(id);
        }
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> open(@PathVariable Long id) {
        return file(id, false);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        return file(id, true);
    }

    private ResponseEntity<Resource> file(Long id, boolean download) {
        SupplierInvoice invoice = invoices.find(id);
        Resource resource;
        try {
            resource = invoices.file(id);
        } catch (SupplierInvoiceService.InvoiceFileMissingException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
        MediaType type = invoice.getFileContentType() == null
                ? MediaType.APPLICATION_OCTET_STREAM
                : MediaType.parseMediaType(invoice.getFileContentType());
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(invoice.getFileOriginalName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(resource);
    }

    private String redirect(Long id) {
        return "redirect:/invoices/" + id;
    }
}
