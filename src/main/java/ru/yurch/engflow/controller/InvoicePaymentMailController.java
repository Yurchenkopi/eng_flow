package ru.yurch.engflow.controller;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.service.AccountingRecipientService;
import ru.yurch.engflow.service.InvoiceLetterComposer;
import ru.yurch.engflow.service.InvoiceMailFiles;
import ru.yurch.engflow.service.InvoicePaymentMailService;
import ru.yurch.engflow.service.RfqService;

@Controller
@RequestMapping("/invoices/payment-mail")
public class InvoicePaymentMailController {

    private static final String BASE = "/invoices/payment-mail/";
    private static final String EDITOR = "supplier-invoices/payment-mail-editor";
    private static final String MESSAGE = "supplier-invoices/payment-mail-message";
    private final InvoiceLetterComposer composer;
    private final InvoicePaymentMailService mail;
    private final InvoiceMailFiles files;
    private final AccountingRecipientService recipients;
    private final RfqService rfq;
    private final MailAccountService accounts;

    public InvoicePaymentMailController(
            InvoiceLetterComposer composer,
            InvoicePaymentMailService mail,
            InvoiceMailFiles files,
            AccountingRecipientService recipients,
            RfqService rfq,
            MailAccountService accounts) {
        this.composer = composer;
        this.mail = mail;
        this.files = files;
        this.recipients = recipients;
        this.rfq = rfq;
        this.accounts = accounts;
    }

    @GetMapping("/prepare")
    public String prepare(@RequestParam(required = false) List<Long> invoiceIds, Model model, RedirectAttributes redirect) {
        try {
            var draft = editor(invoiceIds, model);

            model.addAttribute("subject", draft.subject());
            model.addAttribute("body", draft.body());
            return EDITOR;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
            return "redirect:/invoices";
        }
    }

    @PostMapping("/revise")
    public String revise(
            @RequestParam List<Long> invoiceIds,
            @RequestParam(defaultValue = "") String recipientText,
            @RequestParam(defaultValue = "") String subject,
            @RequestParam(defaultValue = "") String body,
            @RequestParam(defaultValue = "0") Long signatureId,
            Model model) {
        editor(invoiceIds, model);
        fields(model, invoiceIds, recipientText, subject, body, signatureId);
        return EDITOR;
    }

    @PostMapping("/preview")
    public String preview(
            @RequestParam List<Long> invoiceIds,
            @RequestParam(defaultValue = "") String recipientText,
            @RequestParam(defaultValue = "") String subject,
            @RequestParam(defaultValue = "") String body,
            @RequestParam(defaultValue = "0") Long signatureId,
            Model model) {
        fields(model, invoiceIds, recipientText, subject, body, signatureId);
        try {
            model.addAttribute("letter", mail.preview(invoiceIds, recipientText, subject, body, signatureId));
            model.addAttribute("confirmPage", true);
            return MESSAGE;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            editor(invoiceIds, model);
            fields(model, invoiceIds, recipientText, subject, body, signatureId);
            model.addAttribute("errorMessage", ex.getMessage());
            return EDITOR;
        }
    }

    private InvoiceLetterComposer.Composition editor(List<Long> invoiceIds, Model model) {
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите хотя бы один счёт");
        }
        if (invoiceIds.stream().distinct().count() > 100) {
            throw new IllegalArgumentException("Выберите не более 100 счетов за раз");
        }
        var draft = composer.compose(invoiceIds);
        var signatures = rfq.signatures();
        var addresses = recipients.all();
        model.addAttribute("hasDefaultAccountingRecipients",
                addresses.stream().anyMatch(AccountingRecipientService.Recipient::selectedByDefault));
        model.addAttribute("recipientText", addresses.stream().filter(AccountingRecipientService.Recipient::selectedByDefault)
                .map(AccountingRecipientService.Recipient::address).collect(Collectors.joining("\n")));
        model.addAttribute("draft", draft);
        model.addAttribute("missingFiles", draft.bills().stream().anyMatch(b -> !b.available()));
        model.addAttribute("invoiceIds", draft.bills().stream().map(b -> b.id()).toList());
        model.addAttribute("addresses", addresses);
        model.addAttribute("signatures", signatures);
        model.addAttribute("signatureId", signatures.stream().filter(RfqService.Signature::preferred)
                .map(RfqService.Signature::id).findFirst().orElse(0L));
        model.addAttribute("account", accounts.currentSettings().orElse(null));
        return draft;
    }

    private void fields(Model model, List<Long> invoiceIds, String recipientText, String subject, String body, Long signatureId) {
        model.addAttribute("invoiceIds", invoiceIds);
        model.addAttribute("recipientText", recipientText);
        model.addAttribute("subject", subject);
        model.addAttribute("body", body);
        model.addAttribute("signatureId", signatureId);
    }

    @PostMapping("/{id}/send")
    public String send(@PathVariable UUID id, @RequestParam(defaultValue = "false") boolean confirmRepeat, RedirectAttributes redirect) {
        try {
            mail.send(id, confirmRepeat);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:" + BASE + id;
    }

    @PostMapping("/{id}/retry-copy")
    public String retryCopy(@PathVariable UUID id, RedirectAttributes redirect) {
        try {
            mail.retryCopy(id);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:" + BASE + id;
    }

    @GetMapping("/{id}")
    public String message(@PathVariable UUID id, Model model) {
        model.addAttribute("letter", mail.get(id));
        model.addAttribute("confirmPage", false);
        return MESSAGE;
    }

    @GetMapping("/invoice/{id}/history")
    public String history(@PathVariable long id, Model model) {
        model.addAttribute("entries", mail.history(id));
        model.addAttribute("invoiceId", id);
        return "supplier-invoices/payment-mail-history";
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public String invalidRequest(RuntimeException ex, RedirectAttributes redirect) {
        redirect.addFlashAttribute("errorMessage", ex.getMessage());
        return "redirect:/invoices";
    }

    @GetMapping("/files/{id}")
    public ResponseEntity<Resource> original(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        InvoiceMailFiles.Document file;
        try {
            file = files.document(id);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        MediaType type = MediaType.APPLICATION_OCTET_STREAM;
        try {
            if (file.contentType() != null) {
                type = MediaType.parseMediaType(file.contentType());
            }
        } catch (IllegalArgumentException ex) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        boolean inline = !download && Set.of("application/pdf", "image/png", "image/jpeg").contains(type.toString());
        var disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(inline ? type : MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("Content-Security-Policy", "sandbox").header("X-Content-Type-Options", "nosniff").body(file.resource());
    }
}
