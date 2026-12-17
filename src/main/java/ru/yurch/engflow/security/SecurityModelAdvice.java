package ru.yurch.engflow.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.ResponseStatus;

@ControllerAdvice
public class SecurityModelAdvice {

    private final AccessService access;
    private final CurrentUserService current;

    public SecurityModelAdvice(AccessService access, CurrentUserService current) {
        this.access = access;
        this.current = current;
    }

    @ModelAttribute("permissions")
    public AccessService permissions() {
        return access;
    }

    @ModelAttribute("currentUser")
    public CurrentUserService.Actor currentUser() {
        return current.find();
    }

    @ExceptionHandler(AccessDeniedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public String denied(org.springframework.ui.Model model) {
        model.addAttribute("permissions", access);
        model.addAttribute("currentUser", current.find());
        return "security/403";
    }
}
