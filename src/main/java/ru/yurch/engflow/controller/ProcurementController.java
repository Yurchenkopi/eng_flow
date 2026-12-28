package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RequestBody;
import ru.yurch.engflow.service.ProcurementLineBatch;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.SupplierDeliveryService;
import ru.yurch.engflow.service.SupplierInvoiceService;

@Controller
@RequestMapping("/projects/{projectId}/procurements")
public class ProcurementController {

    private final ru.yurch.engflow.security.AccessService access;
    private final ProcurementService service;
    private final ProjectService projects;
    private final OrganizationService organizations;
    private final SupplierDeliveryService deliveries;
    private final SupplierInvoiceService invoices;

    public ProcurementController(
            ru.yurch.engflow.security.AccessService access,
            ProcurementService service,
            ProjectService projects,
            OrganizationService organizations,
            SupplierDeliveryService deliveries,
            SupplierInvoiceService invoices) {
        this.access = access;
        this.service = service;
        this.projects = projects;
        this.organizations = organizations;
        this.deliveries = deliveries;
        this.invoices = invoices;
    }

    @GetMapping
    public String list(
            @PathVariable Long projectId,
            @RequestParam(defaultValue = "created") String sort,
            @RequestParam(defaultValue = "desc") String direction,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(required = false) Long supplierId,
            Model model) {
        sort = java.util.Set.of("supplier", "sequence", "created", "status").contains(sort) ? sort : "created";
        direction = "asc".equals(direction) ? "asc" : "desc";
        var scoped = service.findByProject(projectId, sort, direction).stream()
                .filter(p -> ContractContext.includes(model, p.getContractLineId()))
                .toList();
        String query = search.strip().toLowerCase(java.util.Locale.ROOT);
        var procurements = scoped.stream()
                .filter(p -> supplierId == null || supplierId.equals(p.getSupplier().getId()))
                .filter(p -> (p.getDisplayNumber() + " " + p.getSupplier().getName() + " "
                        + java.util.Objects.toString(p.getSupplier().getShortName(), "")).toLowerCase(java.util.Locale.ROOT)
                        .contains(query))
                .toList();
        model.addAttribute("suppliers", scoped.stream().map(Procurement::getSupplier)
                .collect(Collectors.toMap(ru.yurch.engflow.model.Organization::getId, supplier -> supplier, (first, next) -> first,
                        java.util.LinkedHashMap::new))
                .values());
        model.addAttribute("search", search);
        model.addAttribute("supplierId", supplierId);
        model.addAttribute("sort", sort);
        model.addAttribute("direction", direction);
        model.addAttribute("project", projects.findById(projectId));
        model.addAttribute("procurements", procurements);
        model.addAttribute("lineCounts",
                procurements.stream().collect(Collectors.toMap(Procurement::getId, p -> service.lineCount(p.getId()))));
        model.addAttribute("invoiceCounts",
                procurements.stream().collect(Collectors.toMap(Procurement::getId, p -> service.invoiceCount(p.getId()))));
        model.addAttribute("statuses", service.statusesFor(procurements));
        model.addAttribute("requestStates", service.requestStatesFor(procurements));
        return "procurements/list";
    }

    @GetMapping("/new")
    public String createForm(@PathVariable Long projectId, Model model) {
        model.addAttribute("procurement", new Procurement());
        formData(projectId, "Новая закупка", model);
        return "procurements/form";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @ModelAttribute Procurement procurement,
            @RequestParam(required = false) java.util.List<Long> lineItemIds,
            @RequestParam(required = false) java.util.List<BigDecimal> lineQuantities,
            RedirectAttributes redirect,
            Model model) {
        try {
            Procurement saved = service.createWithLines(projectId, procurement, requested(lineItemIds, lineQuantities));
            redirect.addFlashAttribute("successMessage", "Закупка создана");
            return redirect(projectId, saved.getId());
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            model.addAttribute("errorMessage", exception.getMessage());
            procurement.setId(null);
            model.addAttribute("procurement", procurement);
            if (lineItemIds != null && lineQuantities != null && lineItemIds.size() == lineQuantities.size()) {
                model.addAttribute("draftItems", requested(lineItemIds, lineQuantities));
            }
            formData(projectId, "Новая закупка", model);
            return "procurements/form";
        }
    }

    public record AvailableOption(Long id, String label, BigDecimal remaining, BigDecimal step, String unit) {
    }

    @GetMapping("/available-items")
    @org.springframework.web.bind.annotation.ResponseBody
    public java.util.List<AvailableOption> availableItems(
            @PathVariable Long projectId,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Long contractLineId,
            @RequestParam(required = false) Long procurementId) {
        if (!access.project(projectId)) {
            throw new org.springframework.security.access.AccessDeniedException("Недостаточно прав на проект");
        }
        if (procurementId != null) {
            var order = service.find(projectId, procurementId);
            supplierId = order.getSupplier().getId();
            contractLineId = order.getContractLineId();
        } else if (supplierId == null || contractLineId == null) {
            return java.util.List.of();
        }
        return service.availableItems(projectId, contractLineId, supplierId, procurementId).stream().map(a -> {
            var item = a.item().getCatalogItem();
            return new AvailableOption(a.item().getId(), java.util.Objects.toString(item.getDesignation(), "") + " — " + item.getName(),
                    a.remaining(), item.getQuantityStep(), item.getUnit());
        }).toList();
    }

    @ResponseBody
    @PostMapping(value = "/{id}/lines/batch", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> saveLines(@PathVariable Long projectId, @PathVariable Long id, @RequestBody ProcurementLineBatch.Form form) {
        try {
            service.saveLines(projectId, id, form);
            return ResponseEntity.ok(Map.of("saved", true));
        } catch (ProcurementLineBatch.Invalid ex) {
            return ResponseEntity.status(422).body(Map.of("message", ex.getMessage(), "errors", List.of(ex.problem())));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(409).body(Map.of("message", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(422).body(Map.of("message", ex.getMessage()));
        }
    }

    @PostMapping("/{id}/lines/bulk")
    public String addLines(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @RequestParam(required = false) java.util.List<Long> lineItemIds,
            @RequestParam(required = false) java.util.List<BigDecimal> lineQuantities,
            RedirectAttributes redirect) {
        try {
            service.addLines(projectId, id, requested(lineItemIds, lineQuantities));
            redirect.addFlashAttribute("successMessage", "Позиции добавлены в закупку");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, id);
    }

    private java.util.List<ProcurementService.RequestedItem> requested(java.util.List<Long> ids, java.util.List<BigDecimal> quantities) {
        if (ids == null || ids.isEmpty()) {
            return java.util.List.of();
        }
        if (quantities == null || ids.size() != quantities.size()) {
            throw new IllegalArgumentException("Для каждой позиции укажите количество");
        }
        var result = new java.util.ArrayList<ProcurementService.RequestedItem>();
        for (int i = 0; i < ids.size(); i++) {
            result.add(new ProcurementService.RequestedItem(ids.get(i), quantities.get(i)));
        }
        return result;
    }

    @GetMapping("/from-configuration")
    public String configurationDraft(
            @PathVariable Long projectId,
            @RequestParam(required = false) Long procurementSupplierId,
            @RequestParam(required = false) java.util.List<Long> itemIds,
            @RequestParam(defaultValue = "false") boolean allowUnlistedSupplier,
            Model model,
            RedirectAttributes redirect) {
        try {
            Long scope = (Long) model.getAttribute("scopeId");
            var selected = scope == null
                    ? service.selectedForConfiguration(projectId, procurementSupplierId, itemIds, allowUnlistedSupplier)
                    : service.selectedForConfiguration(projectId, procurementSupplierId, itemIds, allowUnlistedSupplier, scope);
            var contract = scope == null ? null : service.context(projectId, scope);
            model.addAttribute("chosen", contract);
            model.addAttribute("project", projects.findById(projectId));
            model.addAttribute("supplier", organizations.findById(procurementSupplierId));
            model.addAttribute("items", selected);
            model.addAttribute("allowUnlistedSupplier", allowUnlistedSupplier);
            model.addAttribute("remaining", selected.stream().collect(Collectors.toMap(ProjectItem::getId,
                    item -> !model.containsAttribute("activeLines")
                            ? item.getRequiredQuantity().subtract(service.progress(item).plannedQuantity())
                            : service.remaining(item, contract))));
            return "procurements/configuration-draft";
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return "redirect:/projects/" + projectId + "/configuration";
        }
    }

    @PostMapping("/from-configuration")
    public String createFromConfiguration(
            @PathVariable Long projectId,
            @RequestParam Long procurementSupplierId,
            @RequestParam java.util.List<Long> itemIds,
            @RequestParam(required = false) java.util.List<BigDecimal> requestedQuantities,
            @RequestParam(defaultValue = "false") boolean allowUnlistedSupplier,
            Model model,
            RedirectAttributes redirect) {
        if (requestedQuantities == null) {
            return configurationDraft(projectId, procurementSupplierId, itemIds, allowUnlistedSupplier, model, redirect);
        }
        try {
            Long scope = (Long) model.getAttribute("scopeId");
            Procurement saved = model.containsAttribute("activeLines")
                    ? service.createFromConfiguration(projectId, procurementSupplierId, itemIds, requestedQuantities, allowUnlistedSupplier,
                            scope == null && model.containsAttribute("preliminary") ? 0L : scope)
                    : service.createFromConfiguration(projectId, procurementSupplierId, itemIds, requestedQuantities,
                            allowUnlistedSupplier);
            redirect.addFlashAttribute("successMessage", "Закупка создана");
            return redirect(projectId, saved.getId());
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return "redirect:/projects/" + projectId + "/configuration";
        }
    }

    @PostMapping("/{id}/bind")
    public String bind(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @RequestParam Long contractLineId,
            RedirectAttributes redirect) {
        try {
            service.bindContract(projectId, id, contractLineId);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return redirect(projectId, id);
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long projectId, @PathVariable Long id, Model model) {
        Procurement procurement = service.find(projectId, id);
        var procurementLines = service.lines(id);
        var available = service.availableItems(projectId, procurement.getContractLineId(), procurement.getSupplier().getId(), id);
        var availableItems = available.stream().map(ProcurementService.AvailableItem::item).toList();
        var remainingToPlan = available.stream()
                .collect(Collectors.toMap(a -> a.item().getId(), ProcurementService.AvailableItem::remaining));
        model.addAttribute("project", procurement.getProject());
        model.addAttribute("procurement", procurement);
        model.addAttribute("procurementLines", procurementLines);
        if (procurement.getContractLine() == null) {
            model.addAttribute("comparison", service.comparison(projectId, procurementLines));
        }
        var procurementInvoices = service.invoices(id);
        model.addAttribute("receivable", invoices.receivable(procurementInvoices, id));
        model.addAttribute("invoices", procurementInvoices);
        model.addAttribute("invoiceSummaries", invoices.invoiceSummaries(procurementInvoices));
        var invoiceCandidates = invoices.candidatesForProcurement(projectId, id);
        model.addAttribute("invoiceCandidates", invoiceCandidates);
        model.addAttribute("candidateProjects", invoices.projectsForInvoices(invoiceCandidates));
        model.addAttribute("financialSummary", invoices.financialSummary(id));
        model.addAttribute("deliveries", deliveries.findByProcurement(projectId, id));
        model.addAttribute("status", service.status(procurement));
        model.addAttribute("rfqState", service.requestState(id));
        model.addAttribute("lineRevision", ProcurementLineBatch.revision(procurement, procurementLines));
        model.addAttribute("projectItems", availableItems);
        model.addAttribute("remainingToPlan", remainingToPlan);
        model.addAttribute("lineMax", procurementLines.stream().collect(Collectors.toMap(ProcurementLine::getId, service::maxAllowed)));
        var minimums = service.minimumQuantities(id);
        model.addAttribute("lineMinimums", minimums);
        model.addAttribute("inputMinimums", procurementLines.stream().collect(Collectors.toMap(ProcurementLine::getId, line -> {
            var step = line.getProjectItem().getCatalogItem().getQuantityStep();
            return minimums.getOrDefault(line.getId(), step).divide(step, 0, java.math.RoundingMode.CEILING).multiply(step).max(step);
        })));
        model.addAttribute("lineProgress",
                procurementLines.stream().collect(Collectors.toMap(ProcurementLine::getId, deliveries::progress)));
        return "procurements/details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long projectId, @PathVariable Long id, Model model) {
        model.addAttribute("procurement", service.find(projectId, id));
        formData(projectId, "Редактирование закупки", model);
        return "procurements/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @ModelAttribute Procurement procurement,
            RedirectAttributes redirect,
            Model model) {
        try {
            service.update(projectId, id, procurement);
            redirect.addFlashAttribute("successMessage", "Закупка обновлена");
            return redirect(projectId, id);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            procurement.setId(id);
            model.addAttribute("errorMessage", exception.getMessage());
            model.addAttribute("procurement", procurement);
            formData(projectId, "Редактирование закупки", model);
            return "procurements/form";
        }
    }

    @PostMapping("/{id}/rfq-sent")
    public String markRfq(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean confirmed,
            RedirectAttributes redirect) {
        if (!confirmed) {
            redirect.addFlashAttribute("errorMessage", "Подтвердите, что запрос уже отправлен вне EngFlow");
            return redirect(projectId, id);
        }
        try {
            service.markRfqSent(projectId, id);
            redirect.addFlashAttribute("successMessage", "Запрос отмечен вручную. Электронное письмо не отправлялось");
        } catch (IllegalStateException | IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return redirect(projectId, id);
    }

    @PostMapping("/{id}/rfq-sent/cancel")
    public String cancelRfq(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean confirmed,
            RedirectAttributes redirect) {
        if (!confirmed) {
            redirect.addFlashAttribute("errorMessage", "Подтвердите отмену отметки о запросе");
            return redirect(projectId, id);
        }
        try {
            service.cancelRfqSent(projectId, id);
            redirect.addFlashAttribute("successMessage", "Отметка о запросе отменена. История отправки сохранена");
        } catch (IllegalStateException | IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return redirect(projectId, id);
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long projectId, @PathVariable Long id, RedirectAttributes redirect) {
        try {
            service.delete(projectId, id);
            redirect.addFlashAttribute("successMessage", "Закупка удалена");
            return "redirect:/projects/" + projectId + "/procurements";
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
            return redirect(projectId, id);
        }
    }

    @PostMapping("/delete-selected")
    public String deleteSelected(
            @PathVariable Long projectId,
            @RequestParam(required = false) java.util.List<Long> procurementIds,
            RedirectAttributes redirect) {
        if (procurementIds == null || procurementIds.isEmpty()) {
            redirect.addFlashAttribute("errorMessage", "Выберите закупки для удаления");
            return "redirect:/projects/" + projectId + "/procurements";
        }
        access.requireProjectSelection("procurement", projectId, procurementIds);
        int deleted = 0;
        java.util.List<String> errors = new java.util.ArrayList<>();
        for (Long id : new java.util.LinkedHashSet<>(procurementIds)) {
            try {
                service.delete(projectId, id);
                deleted++;
            } catch (RuntimeException exception) {
                if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                    throw denied;
                }
                errors.add(exception.getMessage());
            }
        }
        if (deleted > 0) {
            redirect.addFlashAttribute("successMessage", "Удалено закупок: " + deleted);
        }
        if (!errors.isEmpty()) {
            redirect.addFlashAttribute("errorMessage", String.join("; ", errors));
        }
        return "redirect:/projects/" + projectId + "/procurements";
    }

    @PostMapping("/{id}/lines")
    public String addLine(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @ModelAttribute ProcurementLine line,
            RedirectAttributes redirect) {
        try {
            service.addLine(projectId, id, line);
            redirect.addFlashAttribute("successMessage", "Позиция добавлена в закупку");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, id);
    }

    @PostMapping("/{id}/lines/{lineId}/quantity")
    public String updateLineQuantity(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @PathVariable Long lineId,
            @RequestParam BigDecimal requestedQuantity,
            RedirectAttributes redirect) {
        try {
            service.updateLineQuantity(projectId, id, lineId, requestedQuantity);
            redirect.addFlashAttribute("successMessage", "Количество обновлено");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, id);
    }

    @PostMapping("/{id}/lines/{lineId}/delete")
    public String deleteLine(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @PathVariable Long lineId,
            RedirectAttributes redirect) {
        try {
            service.deleteLine(projectId, id, lineId);
            redirect.addFlashAttribute("successMessage", "Позиция удалена из закупки");
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return redirect(projectId, id);
    }

    private void formData(Long projectId, String title, Model model) {
        model.addAttribute("project", projects.findById(projectId));
        var current = (ru.yurch.engflow.model.Procurement) model.getAttribute("procurement");
        var choices = new java.util.ArrayList<>(organizations.findSuppliers());
        if (current != null && current.getId() != null) {
            var supplier = service.find(projectId, current.getId()).getSupplier();
            if (choices.stream().noneMatch(o -> o.getId().equals(supplier.getId()))) {
                choices.add(supplier);
            }
        }
        model.addAttribute("suppliers", choices);
        model.addAttribute("pageTitle", title);
    }

    private String redirect(Long projectId, Long id) {
        return "redirect:/projects/" + projectId + "/procurements/" + id;
    }
}
