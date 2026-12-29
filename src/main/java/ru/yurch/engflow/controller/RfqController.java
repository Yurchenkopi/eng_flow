package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.service.RfqDocuments;
import ru.yurch.engflow.service.RfqMailService;
import ru.yurch.engflow.service.RfqService;
import ru.yurch.engflow.service.RfqService.Scope;
import ru.yurch.engflow.service.RfqService.TemplateCategory;
import ru.yurch.engflow.service.UniversalLetterComposer;

@Controller
public class RfqController {

    private final RfqService service;
    private final AccessService access;
    private final CurrentUserService users;

    private final RfqMailService delivery;
    private final MailAccountService accounts;

    public RfqController(
            RfqService service,
            AccessService access,
            CurrentUserService users,
            RfqMailService delivery,
            MailAccountService accounts) {
        this.service = service;
        this.access = access;
        this.users = users;
        this.delivery = delivery;
        this.accounts = accounts;
    }

    @ModelAttribute("descriptions")
    public Map<String, String> descriptions() {
        return RfqDocuments.DESCRIPTIONS;
    }

    @ModelAttribute("labels")
    public Map<String, String> labels() {
        return Map.of("greeting", "Приветствие", "contactName", "Имя контакта", "supplierName", "Поставщик",
                "projectDesignation", "Проект", "contractNumber", "Договор", "items", "Перечень изделий",
                "userName", "Имя отправителя", "signature", "Подпись", "date", "Дата");
    }

    @GetMapping("/supplier-requests/compose")
    public String compose(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(required = false) Long procurementId,
            @RequestParam(required = false) List<String> key,
            @RequestParam(defaultValue = "false") boolean includeCovered,
            Model model) {
        var scope = new Scope(projectId, contractId, procurementId);
        model.addAttribute("scope", scope);
        var rows = service.sources(scope, key);
        boolean defaults = procurementId != null && (key == null || key.isEmpty()) && !includeCovered;
        if (defaults && rows.stream().anyMatch(r -> r.remaining().signum() > 0)) {
            var needed = rows.stream().filter(r -> r.remaining().signum() > 0).toList();
            model.addAttribute("hiddenCovered", rows.size() - needed.size());
            rows = needed;
        }
        var supplier = service.purchaseSupplier(scope);
        model.addAttribute("rows", rows);
        model.addAttribute("supplier", supplier);
        var context = new RfqDocuments.Context(
                String.join(", ", rows.stream().map(RfqService.Source::projectDesignation).distinct().toList()),
                String.join(", ",
                        rows.stream().map(RfqService.Source::contractNumber).filter(java.util.Objects::nonNull).distinct().toList()),
                users.require().fullName(), service.signature(), LocalDate.now());
        var external = RfqDocuments.aggregate(rows.stream().map(r -> new RfqDocuments.Row(r.catalogId(), r.designation(), r.name(),
                r.unit(), r.suggested(procurementId != null)))
                .toList());
        model.addAttribute("externalRows", external);
        var signatures = service.signatures();
        model.addAttribute("signatures", signatures);
        model.addAttribute("defaultSignatureId", signatures.stream().filter(RfqService.Signature::preferred)
                .mapToLong(RfqService.Signature::id).findFirst().orElse(0));
        model.addAttribute("hints", RfqDocuments.hints("", supplier, context, external));
        model.addAttribute("contacts", service.contacts(procurementId));
        model.addAttribute("templates", service.templates());
        model.addAttribute("variables", RfqDocuments.VARIABLES);
        return "rfq/compose";
    }

    @PostMapping("/supplier-requests/prepare")
    public String prepare(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(required = false) Long procurementId,
            @RequestParam List<String> key,
            @RequestParam List<BigDecimal> quantity,
            @RequestParam(required = false, defaultValue = "") Set<String> additional,
            @RequestParam MultiValueMap<String, String> fields,
            @RequestParam(required = false) List<Long> contactId,
            @RequestParam(defaultValue = "") String pasted,
            @RequestParam long templateId,
            @RequestParam(required = false) Long signatureId,
            @RequestParam String format,
            @RequestParam String subject,
            @RequestParam String body,
            Model model) {
        var rows = new ArrayList<RfqService.Selection>();
        if (key.size() != quantity.size()) {
            throw new IllegalArgumentException("Проверьте выбранные количества");
        }
        for (int i = 0; i < key.size(); i++) {
            rows.add(new RfqService.Selection(key.get(i), quantity.get(i), additional.contains(key.get(i))));
        }
        var entries = new ArrayList<RfqService.Address>();
        if (contactId != null) {
            contactId.stream().filter(java.util.Objects::nonNull).forEach(id -> entries.add(new RfqService.Address(null, null, id)));
        }
        var email = fields.get("email");
        var contactName = fields.get("contactName");
        if (email != null) {
            for (int i = 0; i < email.size(); i++) {
                entries.add(new RfqService.Address(email.get(i), contactName != null && contactName.size() > i ? contactName.get(i) : "",
                        null));
            }
        }
        var result = service.prepare(new RfqService.Command(new Scope(projectId, contractId, procurementId), rows, entries, pasted,
                templateId, format, subject, body, signatureId));
        if (result.preview() != null) {
            model.addAttribute("preview", result.preview());
            return "rfq/preview";
        }
        return "redirect:/supplier-requests/" + result.id();
    }

    @GetMapping("/supplier-requests/{id:\\d+}")
    public String detail(@PathVariable long id, Model model) {
        var draft = service.draft(id);
        model.addAttribute("draft", draft);
        boolean own = draft.head().authorId() == users.require().id();
        model.addAttribute("ownRequest", own);
        var account = own ? accounts.currentSettings().orElse(null) : null;
        model.addAttribute("mailAccount", account);
        model.addAttribute("senderToken", account == null ? "" : RfqMailService.senderToken(account));
        model.addAttribute("variables", RfqDocuments.VARIABLES);
        return "rfq/details";
    }

    @PostMapping("/supplier-requests/{id}/letters/{letter}/revise")
    public String revise(@PathVariable long id, @PathVariable long letter, @RequestParam String subject, @RequestParam String body) {
        service.revise(id, letter, subject, body);
        return "redirect:/supplier-requests/" + id + "#letter-" + letter;
    }

    @PostMapping("/supplier-requests/{id}/register")
    public String register(
            @PathVariable long id,
            @RequestParam(required = false) Set<Long> letters,
            @RequestParam(defaultValue = "false") boolean confirmed,
            @RequestParam(defaultValue = "false") boolean verifiedUnknown,
            @RequestParam MultiValueMap<String, String> fields,
            Model model) {
        var draft = service.draft(id);
        var revisions = selectedRevisions(letters, fields);
        if (confirmed) {
            service.register(id, letters, revisions, verifiedUnknown);
            return "redirect:/supplier-requests/" + id + "?registered";
        }
        var selected = draft.letters().stream().filter(m -> revisions.containsKey(m.id())).toList();
        if (selected.isEmpty() || selected.size() != revisions.size() || selected.stream().anyMatch(m -> !m.manualSelectable()
                || revisions.get(m.id()) != m.revision())) {
            throw new IllegalArgumentException("Выберите доступные письма в актуальном предпросмотре запроса");
        }
        model.addAttribute("requestId", id);
        model.addAttribute("letters", selected);
        model.addAttribute("hasUnknown", selected.stream().anyMatch(RfqService.Letter::unknown));
        return "rfq/register-confirm";
    }

    @PostMapping("/supplier-requests/{id}/send")
    public String send(
            @PathVariable long id,
            @RequestParam(required = false) Set<Long> letters,
            @RequestParam String senderToken,
            @RequestParam MultiValueMap<String, String> fields) {
        delivery.send(id, letters, selectedRevisions(letters, fields), senderToken);
        return "redirect:/supplier-requests/" + id + "?mailResult";
    }

    private static Map<Long, Long> selectedRevisions(Set<Long> letters, MultiValueMap<String, String> fields) {
        var versions = new java.util.HashMap<Long, Long>();
        if (letters != null) {
            for (long letter : letters) {
                try {
                    versions.put(letter, Long.parseLong(fields.getFirst("revision-" + letter)));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Обновите предпросмотр письма");
                }
            }
        }
        return versions;
    }

    @PostMapping("/supplier-requests/{id}/letters/{letter}/copy")
    public String copy(@PathVariable long id, @PathVariable long letter, @RequestParam long revision) {
        delivery.retryCopy(id, letter, revision);
        return "redirect:/supplier-requests/" + id + "#letter-" + letter;
    }

    @PostMapping("/supplier-requests/{id}/letters/{letter}/release")
    public String release(
            @PathVariable long id,
            @PathVariable long letter,
            @RequestParam long revision,
            @RequestParam(defaultValue = "false") boolean checked) {
        if (!checked) {
            throw new IllegalArgumentException("Подтвердите проверку результата отправки");
        }
        service.releaseUnknown(id, letter, revision);
        return "redirect:/supplier-requests/" + id + "#letter-" + letter;
    }

    @GetMapping("/supplier-requests/{id}/attachment")
    public ResponseEntity<Resource> attachment(@PathVariable long id) {
        var f = service.download(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(RfqDocuments.MIME)).header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(f.name(), StandardCharsets.UTF_8).build().toString()).body(f.resource());
    }

    @GetMapping("/supplier-requests/history")
    public String history(
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) Long contractId,
            @RequestParam(required = false) Long procurementId,
            Model model) {
        var scope = new Scope(projectId, contractId, procurementId);
        model.addAttribute("scope", scope);
        model.addAttribute("entries", service.history(scope));
        return "rfq/history";
    }

    @GetMapping("/account/rfq-signature")
    public String signature(Model model) {
        model.addAttribute("signatures", service.signatures());
        return "rfq/signature";
    }

    @PostMapping("/account/rfq-signature")
    public String signature(
            @RequestParam(required = false) Long id,
            @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "") String body,
            @RequestParam(defaultValue = "false") boolean preferred,
            @RequestParam(defaultValue = "save") String action) {
        switch (action) {
            case "save" -> service.saveSignature(id, name, body, preferred);
            case "delete" -> service.deleteSignature(requiredId(id));
            case "default" -> service.defaultSignature(requiredId(id));
            default -> throw new IllegalArgumentException("Неизвестное действие");
        }
        return "redirect:/account/rfq-signature?saved";
    }

    private static long requiredId(Long id) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException("Выберите запись");
        }
        return id;
    }

    private void administrator() {
        if (!access.admin()) {
            throw new org.springframework.security.access.AccessDeniedException("Только для администратора");
        }
    }

    @GetMapping("/admin/rfq-templates")
    public String templates(
            @RequestParam(required = false) Long id,
            @RequestParam(defaultValue = "false") boolean newTemplate,
            @RequestParam(defaultValue = "SUPPLIER") TemplateCategory category,
            Model model) {
        administrator();
        var values = templateSettings(category, model);
        model.addAttribute("selected", newTemplate || values.isEmpty() && id == null
                ? null
                : id == null
                        ? values.getFirst()
                        : values.stream()
                                .filter(t -> t.id() == id).findFirst().orElseThrow(() -> new IllegalArgumentException("Шаблон не найден")));
        return "rfq/templates";
    }

    private List<RfqService.Template> templateSettings(TemplateCategory category, Model model) {
        boolean universal = category == TemplateCategory.UNIVERSAL;
        var values = universal ? service.universalTemplates() : service.templates();
        model.addAttribute("templates", values);
        model.addAttribute("category", category.name());
        model.addAttribute("universal", universal);
        model.addAttribute("hints", exampleHints());
        model.addAttribute("variables", universal ? UniversalLetterComposer.VARIABLES : RfqDocuments.VARIABLES);
        return values;
    }

    private RfqDocuments.Context exampleContext() {
        return new RfqDocuments.Context("ИТ000.00.00.000", "Д-001", "Иван Иванов", "С уважением,\nИван Иванов", LocalDate.now());
    }

    private static List<RfqDocuments.Row> exampleRows() {
        return List.of(new RfqDocuments.Row(1, "KF16", "Патрубок", "шт.", BigDecimal.TEN),
                new RfqDocuments.Row(2, "A-02", "Лента", "м", new BigDecimal("2.5")));
    }

    private Map<String, String> exampleHints() {
        return RfqDocuments.hints("Александр", "Поставщик", exampleContext(), exampleRows());
    }

    @PostMapping("/admin/rfq-templates")
    public String template(
            @RequestParam(required = false) Long id,
            @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "") String purpose,
            @RequestParam(defaultValue = "") String subject,
            @RequestParam(defaultValue = "") String body,
            @RequestParam(defaultValue = "HTML") String format,
            @RequestParam(defaultValue = "false") boolean preferred,
            @RequestParam(defaultValue = "save") String action,
            @RequestParam(defaultValue = "SUPPLIER") TemplateCategory category,
            Model model) {
        administrator();
        String path = "redirect:/admin/rfq-templates?category=" + category.name();
        if ("delete".equals(action)) {
            service.deleteTemplate(requiredId(id), category);
            return path + "&deleted";
        }
        if ("preview".equals(action)) {
            var recipient = new RfqDocuments.Recipient("example@example.org", "Александр", null, null, "Поставщик");
            var context = exampleContext();
            var example = category == TemplateCategory.UNIVERSAL
                    ? UniversalLetterComposer.render(subject, body, recipient, context.user(), context.signature(), context.date())
                    : RfqDocuments.render(subject, body, format, recipient, context, exampleRows());
            templateSettings(category, model);
            if (category == TemplateCategory.UNIVERSAL) {
                example = new RfqDocuments.Letter(example.subject(), example.plain(),
                        example.html().replace(UniversalLetterComposer.INLINE_HTML,
                                "<span>[Изображение будет добавлено при подготовке письма]</span>"));
            }
            model.addAttribute("preview", example);
            model.addAttribute("selected", new RfqService.Template(id == null ? 0 : id, name, purpose, subject, body, format, preferred));
            return "rfq/templates";
        }
        if (!"save".equals(action)) {
            throw new IllegalArgumentException("Неизвестное действие");
        }
        long savedId = service.saveTemplate(id, name, purpose, subject, body, format, preferred, category);
        return path + "&id=" + savedId + "&saved";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException e, Model model, HttpServletResponse response) {
        response.setStatus(400);
        model.addAttribute("permissions", access);
        model.addAttribute("currentUser", users.find());
        model.addAttribute("problem", e.getMessage());
        return "rfq/invalid";
    }
}
