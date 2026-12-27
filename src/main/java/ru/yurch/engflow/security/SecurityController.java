package ru.yurch.engflow.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.UserRole;

@Controller
public class SecurityController {

    private final UserAdministrationService users;
    private final AccessService access;

    public SecurityController(UserAdministrationService users, AccessService access) {
        this.users = users;
        this.access = access;
    }

    @GetMapping("/login")
    public String login() {
        return "security/login";
    }

    @org.springframework.web.bind.annotation.RequestMapping("/access-denied")
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public String forbidden() {
        return "security/403";
    }

    @GetMapping("/account/profile")
    public String profile() {
        return "security/profile";
    }

    @GetMapping("/account/password")
    public String password() {
        return "security/password";
    }

    @PostMapping("/account/password")
    public String password(
            @RequestParam String oldPassword,
            @RequestParam String newPassword,
            @RequestParam String confirmation,
            HttpServletRequest request,
            Model model) {
        try {
            users.changePassword(oldPassword, newPassword, confirmation);
            request.getSession().invalidate();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            return "redirect:/login?password";
        } catch (IllegalArgumentException exception) {
            model.addAttribute("error", exception.getMessage());
            return "security/password";
        }
    }

    @GetMapping("/admin/users")
    public String list(@RequestParam(required = false) String query, Model model) {
        model.addAttribute("users", users.list(query));
        model.addAttribute("query", query);
        return "security/users";
    }

    @GetMapping("/admin/users/new")
    public String create(Model model) {
        requireAdmin();
        model.addAttribute("userForm", new UserForm());
        model.addAttribute("roles", UserRole.values());
        return "security/user-form";
    }

    @GetMapping("/admin/users/{id}/edit")
    public String edit(@PathVariable Long id, Model model) {
        model.addAttribute("userForm", users.form(id));
        model.addAttribute("userId", id);
        model.addAttribute("roles", UserRole.values());
        return "security/user-form";
    }

    @PostMapping({"/admin/users", "/admin/users/{id}"})
    public String save(
            @PathVariable(required = false) Long id,
            @Valid @ModelAttribute UserForm userForm,
            BindingResult errors,
            Model model,
            RedirectAttributes redirect) {
        requireAdmin();
        if (!errors.hasErrors()) {
            try {
                users.save(id, userForm);
                redirect.addFlashAttribute("successMessage", "Пользователь сохранён. Предыдущие сессии будут завершены");
                return "redirect:/admin/users";
            } catch (IllegalArgumentException exception) {
                errors.reject("user", exception.getMessage());
            }
        }
        userForm.setPassword(null);
        model.addAttribute("userId", id);
        model.addAttribute("roles", UserRole.values());
        return "security/user-form";
    }

    private void requireAdmin() {
        if (!access.admin()) {
            throw new AccessDeniedException("Требуются права администратора");
        }
    }
}
