package ru.yurch.engflow.security;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class InterfaceSettingsController {

    private final CurrentUserService current;

    public InterfaceSettingsController(CurrentUserService current) {
        this.current = current;
    }

    @GetMapping("/account/interface")
    public String edit(Model model) {
        model.addAttribute("settings", current.require().settings());
        model.addAttribute("schemes", InterfaceSettings.Scheme.values());
        model.addAttribute("styles", InterfaceSettings.Style.values());
        model.addAttribute("sizes", InterfaceSettings.PAGE_SIZES);
        return "security/interface";
    }

    @PostMapping("/account/interface")
    public String save(
            @RequestParam InterfaceSettings.Scheme scheme,
            @RequestParam(required = false) String accent,
            @RequestParam boolean darkHeader,
            @RequestParam boolean compact,
            @RequestParam int pageSize,
            @RequestParam(defaultValue = "PRECISION") InterfaceSettings.Style style,
            RedirectAttributes redirect) {
        try {
            current.saveSettings(new InterfaceSettings(scheme, accent, darkHeader, compact, pageSize, style));
            redirect.addFlashAttribute("successMessage", "Настройки сохранены");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/account/interface";
    }
}
