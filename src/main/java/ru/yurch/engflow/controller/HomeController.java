package ru.yurch.engflow.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import ru.yurch.engflow.service.AccountingService;
import ru.yurch.engflow.service.Dashboard.Category;
import ru.yurch.engflow.service.DashboardService;

@Controller
public class HomeController {

    private final DashboardService dashboard;
    private final ru.yurch.engflow.service.AccountingService accounting;
    private final ru.yurch.engflow.security.AccessService access;

    public HomeController(
            ru.yurch.engflow.service.AccountingService accounting,
            DashboardService dashboard,
            ru.yurch.engflow.security.AccessService access) {
        this.accounting = accounting;
        this.access = access;
        this.dashboard = dashboard;
    }

    @GetMapping("/")
    public String dashboard(
            @RequestParam(required = false) Category category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(required = false) Boolean mine,
            Model model) {
        if (access.accountant() && !access.switchDesks()) {
            return "redirect:/accounting";
        }
        boolean onlyMine = mine == null ? access.lead() && !access.admin() : mine;
        model.addAttribute("mine", onlyMine);
        model.addAttribute("desk", dashboard.load(category, page, onlyMine));
        model.addAttribute("category", category);
        return "dashboard";
    }

    @GetMapping("/accounting")
    public String accounting(
            @RequestParam(defaultValue = "") String query,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(defaultValue = "ALL") AccountingService.Category category,
            @RequestParam(required = false) java.time.LocalDate from,
            @RequestParam(required = false) java.time.LocalDate to,
            @RequestParam(defaultValue = "false") boolean oldestFirst,
            @RequestParam(defaultValue = "1") int page,
            Model model) {
        if (!access.pay()) {
            throw new org.springframework.security.access.AccessDeniedException("Требуются права бухгалтера");
        }
        var filter = new AccountingService.Filter(query, category, from, to, oldestFirst, page, supplierId, projectId);
        model.addAttribute("filter", filter);
        model.addAttribute("desk", accounting.load(filter));
        model.addAttribute("categories", AccountingService.Category.values());
        model.addAttribute("today", java.time.LocalDate.now());
        return "accounting";
    }
}
