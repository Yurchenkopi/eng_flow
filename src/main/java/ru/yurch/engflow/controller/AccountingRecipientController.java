package ru.yurch.engflow.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.service.AccountingRecipientService;

@Controller
@RequestMapping("/admin/accounting-recipients")
public class AccountingRecipientController {

    private static final String BACK = "redirect:/admin/accounting-recipients";
    private final AccountingRecipientService recipients;

    public AccountingRecipientController(AccountingRecipientService recipients) {
        this.recipients = recipients;
    }

    @GetMapping
    public String list(Model model) {
        recipients.requireAdmin();
        model.addAttribute("addresses", recipients.all());
        return "security/accounting-recipients";
    }

    @PostMapping
    public String save(
            @RequestParam(required = false) Long id,
            @RequestParam String address,
            @RequestParam(defaultValue = "") String note,
            @RequestParam(defaultValue = "false") boolean selectedByDefault,
            RedirectAttributes redirect) {
        try {
            recipients.save(id, address, note, selectedByDefault);
            redirect.addFlashAttribute("successMessage", "Адрес бухгалтерии сохранён");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BACK;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        try {
            recipients.delete(id);
            redirect.addFlashAttribute("successMessage", "Адрес удалён. История писем не изменилась");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BACK;
    }
}
