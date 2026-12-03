package ru.yurch.engflow.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import ru.yurch.engflow.service.Dashboard.Category;
import ru.yurch.engflow.service.DashboardService;

@Controller
public class HomeController {

    private final DashboardService dashboard;

    public HomeController(DashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/")
    public String dashboard(@RequestParam(required = false) Category category, @RequestParam(defaultValue = "1") int page, Model model) {
        model.addAttribute("desk", dashboard.load(category, page));
        model.addAttribute("category", category);
        return "dashboard";
    }
}
