package ru.yurch.engflow.controller;

import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import ru.yurch.engflow.service.BatchProcurementService;
import ru.yurch.engflow.service.OrganizationService;

@Controller
public class BatchProcurementController {

    private static final String PENDING = "engflow.purchase-plans";

    private final BatchProcurementService service;
    private final OrganizationService organizations;

    public BatchProcurementController(BatchProcurementService service, OrganizationService organizations) {
        this.service = service;
        this.organizations = organizations;
    }

    private record Plan(BatchProcurementService.Selection selection, List<BatchProcurementService.Row> rows, String returnUrl) {
    }

    @SuppressWarnings("unchecked")
    private Map<String, Plan> plans(HttpSession session) {
        var existing = (Map<String, Plan>) session.getAttribute(PENDING);
        if (existing == null) {
            existing = new LinkedHashMap<>();
            session.setAttribute(PENDING, existing);
        }
        return existing;
    }

    @PostMapping("/configuration/purchase-plan")
    public String preview(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long contractId,
            @RequestParam Set<Long> scope,
            @RequestParam List<String> selection,
            @RequestParam String returnUrl,
            @RequestParam(required = false) Long supplierId,
            HttpSession session,
            Model model) {
        var input = new BatchProcurementService.Selection(projectId, contractId, scope, selection);
        String base = contractId == null ? "/projects/" + projectId + "/configuration" : "/contracts/" + contractId + "/configuration";
        var uri = URI.create(returnUrl);
        if (uri.isAbsolute() || !base.equals(uri.getPath()) || uri.getRawAuthority() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Некорректный адрес возврата");
        }
        var plan = new Plan(input, service.plan(input), returnUrl);
        synchronized (session) {
            Map<String, Plan> pending = plans(session);
            if (pending.size() >= 12) {
                pending.remove(pending.keySet().iterator().next());
            }
            String token = UUID.randomUUID().toString();
            pending.put(token, plan);
            return form(token, plan, plan.rows().stream().map(BatchProcurementService.Row::suggested).toList(), supplierId, false, model);
        }
    }

    @PostMapping("/configuration/purchase-plan/confirm")
    public String confirm(
            @RequestParam String token,
            @RequestParam(required = false) Long supplierId,
            @RequestParam List<BigDecimal> quantities,
            @RequestParam(defaultValue = "false") boolean allowUnlistedSupplier,
            HttpSession session,
            Model model) {
        synchronized (session) {
            var pending = plans(session);
            Plan plan = pending.get(token);
            if (plan == null) {
                model.addAttribute("expired", true);
                return "procurements/batch-result";
            }
            try {
                var created = service.create(plan.selection(), plan.rows(), quantities, supplierId, allowUnlistedSupplier);
                pending.remove(token);
                model.addAttribute("created", created);
                model.addAttribute("returnUrl", plan.returnUrl());
                model.addAttribute("selectionKey", selectionKey(plan.selection()));
                var totals = new LinkedHashMap<Long, BigDecimal>();
                for (int i = 0; i < quantities.size(); i++) {
                    if (quantities.get(i).signum() > 0) {
                        totals.merge(plan.rows().get(i).catalogId(), quantities.get(i), BigDecimal::add);
                    }
                }
                model.addAttribute("processed", java.util.stream.IntStream.range(0, quantities.size())
                        .filter(i -> quantities.get(i).signum() > 0).mapToObj(i -> rowKey(plan.rows().get(i)))
                        .collect(java.util.stream.Collectors.joining(",")));
                model.addAttribute("totals", totals);
                model.addAttribute("products", plan.rows().stream().collect(java.util.stream.Collectors.toMap(
                        BatchProcurementService.Row::catalogId, row -> row, (a, b) -> a, LinkedHashMap::new)));
                return "procurements/batch-result";
            } catch (IllegalArgumentException | IllegalStateException exception) {
                model.addAttribute("errorMessage", exception.getMessage());
                // Keep the submitted values, but refresh the limits for an explicit new
                // confirmation.
                var refreshed = service.plan(plan.selection());
                Map<String, BigDecimal> entered = new LinkedHashMap<>();
                for (int i = 0; i < Math.min(plan.rows().size(), quantities.size()); i++) {
                    entered.put(rowKey(plan.rows().get(i)), quantities.get(i));
                }
                var updated = new Plan(plan.selection(), refreshed, plan.returnUrl());
                pending.put(token, updated);
                List<BigDecimal> values = new ArrayList<>();
                refreshed.forEach(row -> values.add(entered.getOrDefault(rowKey(row), row.suggested())));
                return form(token, updated, values, supplierId, allowUnlistedSupplier, model);
            }
        }
    }

    private String rowKey(BatchProcurementService.Row row) {
        return row.lineId() + ":" + row.itemId();
    }

    private String selectionKey(BatchProcurementService.Selection selection) {
        String base = selection.contractId() == null
                ? "/projects/" + selection.projectId() + "/configuration"
                : "/contracts/" + selection.contractId() + "/configuration";
        return "engflow:configuration:" + base + ":" + selection.scope().stream().map(String::valueOf).sorted()
                .collect(java.util.stream.Collectors.joining(",")) + ":ACTIVE";
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException exception, Model model) {
        model.addAttribute("expired", true);
        model.addAttribute("errorMessage", exception.getMessage());
        return "procurements/batch-result";
    }

    private String form(String token, Plan plan, List<BigDecimal> quantities, Long supplier, boolean allowUnlisted, Model model) {
        model.addAttribute("token", token);
        model.addAttribute("rows", plan.rows());
        model.addAttribute("quantities", quantities);
        model.addAttribute("supplierId", supplier);
        model.addAttribute("allowUnlisted", allowUnlisted);
        model.addAttribute("suppliers", organizations.findSuppliers());
        model.addAttribute("returnUrl", plan.returnUrl());
        return "procurements/batch-plan";
    }
}
