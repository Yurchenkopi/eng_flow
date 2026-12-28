package ru.yurch.engflow.mail;

import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class MailAccountController {

    private static final String PATH = "redirect:/account/mail";
    private static final String TEST_TOKEN = MailAccountController.class.getName() + ".test";
    private final MailAccountService accounts;
    private final MailTransport transport;

    MailAccountController(MailAccountService accounts, MailTransport transport) {
        this.accounts = accounts;
        this.transport = transport;
    }

    @GetMapping("/account/mail")
    public String view(Model model, HttpSession session) {
        model.addAttribute("account", accounts.currentSettings().orElse(null));
        model.addAttribute("providers", accounts.choices());
        model.addAttribute("keyProblem", accounts.keyProblem());
        synchronized (session) {
            Object token = session.getAttribute(TEST_TOKEN);
            if (token == null) {
                token = UUID.randomUUID().toString();
                session.setAttribute(TEST_TOKEN, token);
            }
            model.addAttribute("testToken", token);
        }
        return "security/mail-account";
    }

    @PostMapping("/account/mail")
    public String save(
            @RequestParam String provider,
            @RequestParam String senderName,
            @RequestParam String email,
            @RequestParam(defaultValue = "") String username,
            @RequestParam(defaultValue = "") String password,
            @RequestParam(defaultValue = "false") boolean saveSent,
            @RequestParam(defaultValue = "") String sentFolder,
            RedirectAttributes redirect) {
        try {
            accounts.save(provider, senderName, email, username, password, saveSent, sentFolder);
            redirect.addFlashAttribute("successMessage", "Настройки почтового аккаунта сохранены.");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return PATH;
    }

    @PostMapping("/account/mail/check")
    public String check(RedirectAttributes redirect) {
        try {
            transport.check(accounts.currentCredentials());
            redirect.addFlashAttribute("successMessage", "Проверка подключения прошла успешно. Письмо не отправлялось.");
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return PATH;
    }

    @PostMapping("/account/mail/test")
    public String test(
            @RequestParam(defaultValue = "") String testAddress,
            @RequestParam(defaultValue = "") String token,
            HttpSession session,
            RedirectAttributes redirect) {
        synchronized (session) {
            if (!token.equals(session.getAttribute(TEST_TOKEN))) {
                redirect.addFlashAttribute("errorMessage", "Эта форма уже использована или устарела. Обновите страницу для нового теста.");
                return PATH;
            }
            session.removeAttribute(TEST_TOKEN);
        }
        try {
            var credentials = accounts.currentCredentials();
            String email = testAddress.isBlank() ? credentials.settings().email() : MailAccountService.mailbox(testAddress);
            String plain = "Это тестовое письмо из EngFlow. Отвечать на него не нужно.";
            var input = new MailTransport.Envelope(email, "", "Проверка почтового аккаунта EngFlow", plain, "<p>" + plain + "</p>", null);
            var mime = transport.prepare(credentials.settings(), input);
            MailTransport.MarkerResult marker = null;
            if (credentials.settings().saveSent()) {
                try {
                    marker = transport.captureSentMarker(credentials);
                } catch (RuntimeException ex) {
                    marker = new MailTransport.MarkerResult(null, "IMAP: не получен маркер папки до отправки.");
                }
            }
            var result = transport.send(credentials, mime);
            if (result.status() == MailTransport.SmtpStatus.SENT) {
                String accepted = "Тестовое письмо принято SMTP-сервером. ";
                if (!credentials.settings().saveSent()) {
                    redirect.addFlashAttribute("successMessage", accepted + "Сохранение копии в EngFlow отключено.");
                } else {
                    var copy = marker != null && marker.marker() != null
                            ? transport.saveCopy(credentials, mime, marker.marker())
                            : new MailTransport.CopyResult(MailTransport.CopyStatus.ERROR,
                                    marker == null ? "IMAP: не получен маркер папки до отправки." : marker.error());
                    if (copy.status() == MailTransport.CopyStatus.SAVED) {
                        redirect.addFlashAttribute("successMessage", accepted + "Копия подтверждена в папке отправленных.");
                    } else {
                        redirect.addFlashAttribute("errorMessage", accepted + "Копия не подтверждена. " + copy.error());
                    }
                }
            } else if (result.status() == MailTransport.SmtpStatus.UNKNOWN) {
                redirect.addFlashAttribute("errorMessage",
                        "Результат отправки тестового письма не подтверждён. Проверьте ящик перед новым тестом.");
            } else {
                redirect.addFlashAttribute("errorMessage", "Тестовое письмо не отправлено. " + result.error());
            }
        } catch (IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return PATH;
    }

    @PostMapping("/account/mail/disconnect")
    public String disconnect(RedirectAttributes redirect) {
        accounts.disconnect();
        redirect.addFlashAttribute("successMessage", "Почтовый аккаунт отключён. Сохранённые учётные данные удалены.");
        return PATH;
    }
}
