package ru.yurch.engflow.controller;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.server.ResponseStatusException;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.RfqDocuments;
import ru.yurch.engflow.service.RfqService;
import ru.yurch.engflow.service.UniversalLetterComposer;
import ru.yurch.engflow.service.UniversalMailService;
import ru.yurch.engflow.service.UniversalRecipientExcel;
import ru.yurch.engflow.service.UniversalMailService.Batch;
import ru.yurch.engflow.service.UniversalMailService.Letter;
import ru.yurch.engflow.service.UniversalMailService.Rendered;

@Controller
@RequestMapping("/letters")
public class UniversalMailController {

    private static final String BASE = "redirect:/letters/";
    private static final Set<String> SELECTABLE = Set.of("READY", "STOPPED", "ERROR");
    private static final Map<String, String> BATCH = Map.of("PREVIEW", "Предпросмотр", "RUNNING", "Выполняется", "PAUSED",
            "Приостановлено", "STOPPED", "Остановлено", "DONE", "Завершено");
    private static final Map<String, String> SMTP = Map.of("READY", "Не отправлено", "QUEUED", "В очереди", "SENDING", "Отправляется",
            "SENT", "Принято SMTP", "ERROR", "Не принято SMTP", "UNKNOWN", "Результат не подтверждён", "STOPPED", "Остановлено");
    private static final Map<String, String> COPY = Map.of("NONE", "Нет", "DISABLED", "Отключено", "PENDING", "Ожидает сохранения",
            "SAVING", "Сохраняется", "SAVED", "Сохранена", "ERROR", "Не подтверждена");
    private static final Map<String, String> VARIABLES = Map.of("greeting", "Приветствие", "contactName", "Имя получателя",
            "supplierName", "Организация", "userName", "Имя отправителя", "signature", "Подпись", "date", "Дата");
    private final UniversalMailService mail;
    private final RfqService options;
    private final MailAccountService accounts;
    private final CurrentUserService users;

    public UniversalMailController(UniversalMailService mail, RfqService options, MailAccountService accounts, CurrentUserService users) {
        this.mail = mail;
        this.options = options;
        this.accounts = accounts;
        this.users = users;
    }

    public record RowStatus(int position, String smtp, String copy, String issue) {
    }

    public record Progress(String state, long revision, int processed, int total, int accepted, List<RowStatus> statuses) {
    }

    private static Progress progress(Batch batch) {
        int processed = 0;
        int total = 0;
        int accepted = 0;
        var statuses = new ArrayList<RowStatus>();
        for (Letter letter : batch.letters()) {
            String state = letter.smtpState();
            if (!"READY".equals(state)) {
                total++;
            }
            if (Set.of("SENT", "ERROR", "UNKNOWN").contains(state)) {
                processed++;
            }
            if ("SENT".equals(state)) {
                accepted++;
            }
            statuses.add(new RowStatus(letter.position(), SMTP.getOrDefault(state, state),
                    COPY.getOrDefault(letter.copyState(), letter.copyState()), letter.error()));
        }
        return new Progress(batch.state(), batch.revision(), processed, total, accepted, statuses);
    }

    @GetMapping
    public String compose(Model model) {
        return editor(model, null, "", "", null, List.of(), "", List.of(), List.of(), false);
    }

    @GetMapping("/{id}/reuse")
    public String reuse(@PathVariable UUID id, Model model) {
        var old = mail.get(id);
        var rows = old.letters().stream().map(l -> new RfqService.Address(l.email(), l.name(), null)).toList();
        return editor(model, old, old.sourceSubject(), old.sourceBody(), old.signatureId(), rows, "", List.of(),
                old.files().stream().filter(f -> !f.inlineImage()).map(UniversalMailService.FileInfo::position).toList(),
                old.files().stream().anyMatch(UniversalMailService.FileInfo::inlineImage));
    }

    private String editor(
            Model model,
            Batch old,
            String subject,
            String body,
            Long signatureId,
            List<RfqService.Address> rows,
            String pasted,
            Collection<Long> contacts,
            Collection<Integer> retained,
            boolean retainInline) {
        var signatures = options.signatures();
        long preferred = signatureId == null
                ? signatures.stream().filter(RfqService.Signature::preferred).mapToLong(RfqService.Signature::id).findFirst().orElse(0)
                : signatures.stream().filter(s -> s.id() == signatureId).mapToLong(RfqService.Signature::id).findFirst().orElse(0);
        model.addAttribute("previous", old);
        model.addAttribute("retainedFiles", old == null ? List.of() : old.files().stream().filter(f -> !f.inlineImage()).toList());
        model.addAttribute("previousInline", old == null
                ? null
                : old.files().stream().filter(UniversalMailService.FileInfo::inlineImage)
                        .findFirst().orElse(null));
        model.addAttribute("retainInline", retainInline);
        model.addAttribute("subject", subject);
        model.addAttribute("body", body);
        model.addAttribute("signatureId", preferred);
        model.addAttribute("manualAddresses", rows.isEmpty() ? List.of(new RfqService.Address("", "", null)) : rows);
        model.addAttribute("pasted", pasted);
        model.addAttribute("chosenContacts", Objects.requireNonNullElse(contacts, List.of()));
        model.addAttribute("retained", Objects.requireNonNullElse(retained, List.of()));
        model.addAttribute("contacts", options.universalContacts());
        model.addAttribute("templates", options.universalTemplates());
        model.addAttribute("signatures", signatures);
        model.addAttribute("labels", VARIABLES);
        model.addAttribute("variables", UniversalLetterComposer.VARIABLES);
        model.addAttribute("account", accounts.currentSettings().orElse(null));
        return "letters/compose";
    }

    @PostMapping("/import-recipients")
    @ResponseBody
    public ResponseEntity<?> importRecipients(@RequestParam MultipartFile file) {
        users.require();
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(UniversalRecipientExcel.read(file));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/preview")
    public String preview(
            @RequestParam(required = false) UUID reuseFrom,
            @RequestParam(defaultValue = "") String subject,
            @RequestParam(defaultValue = "") String body,
            @RequestParam(defaultValue = "0") long signatureId,
            @RequestParam(defaultValue = "") String pasted,
            @RequestParam MultiValueMap<String, String> fields,
            @RequestParam(required = false) List<Long> contactId,
            @RequestParam(required = false) List<Integer> retained,
            @RequestParam(required = false) List<MultipartFile> uploads,
            @RequestParam(required = false) MultipartFile inlineUpload,
            @RequestParam(defaultValue = "false") boolean retainInline,
            HttpServletRequest request,
            HttpServletResponse response,
            Model model) {
        var previous = reuseFrom == null ? null : mail.get(reuseFrom);
        List<String> emails = fields.getOrDefault("email", List.of());
        List<String> names = fields.getOrDefault("contactName", List.of());
        var rows = new ArrayList<RfqService.Address>();
        for (int i = 0; i < emails.size(); i++) {
            rows.add(new RfqService.Address(emails.get(i), i < names.size() ? names.get(i) : "", null));
        }
        var files = uploads == null
                ? List.<MultipartFile>of()
                : uploads.stream().filter(f -> !f.isEmpty() || !Objects.toString(f.getOriginalFilename(), "").isEmpty()).toList();
        try {
            var addresses = new ArrayList<>(rows);
            if (contactId != null) {
                contactId.forEach(id -> addresses.add(new RfqService.Address(null, null, id)));
            }
            var recipients = options.universalRecipients(addresses, pasted);
            if (recipients.isEmpty() || recipients.size() > 100) {
                throw new IllegalArgumentException("Укажите от 1 до 100 разных получателей.");
            }
            var sourceLetters = previous == null
                    ? Map.<String, Letter>of()
                    : previous.letters().stream()
                            .collect(Collectors.toMap(Letter::email, Function.identity()));
            var signature = options.signature(signatureId);
            var user = users.require().fullName();
            var today = LocalDate.now();
            var letters = new ArrayList<Rendered>();
            for (var entry : recipients) {
                var old = sourceLetters.get(entry.email());
                // Retain an organization from the sender's own prior snapshot, never from a
                // client-supplied field.
                var recipient = old != null && entry.supplier().isBlank()
                        ? new RfqDocuments.Recipient(entry.email(), entry.name(), null, null, old.organization())
                        : entry;
                var text = UniversalLetterComposer.render(subject, body, recipient, user, signature, today);
                letters.add(new Rendered(recipient.email(), recipient.name(), recipient.supplier(), text.subject(), text.plain(),
                        text.html()));
            }
            var keep = retained == null ? List.<Integer>of() : retained;
            var image = inlineUpload != null
                    && (!inlineUpload.isEmpty() || !Objects.toString(inlineUpload.getOriginalFilename(), "").isEmpty())
                            ? inlineUpload
                            : null;
            boolean hasMarker = body.contains(UniversalLetterComposer.INLINE_MARKER);
            if (hasMarker != (image != null || retainInline)) {
                throw new IllegalArgumentException("Для {{image}} выберите изображение или удалите отметку из текста письма.");
            }
            var snapshot = hasMarker
                    ? mail.preview(subject, body, signatureId, letters, files, reuseFrom, keep, image, retainInline)
                    : mail.preview(subject, body, signatureId, letters, files, reuseFrom, keep);
            return BASE + snapshot.id();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            response.setStatus(400);
            model.addAttribute("errorMessage", ex.getMessage() + ("1".equals(request.getHeader("X-Letter-Preview"))
                    || files.isEmpty() && (inlineUpload == null || inlineUpload.isEmpty())
                            ? ""
                            : " После исправления выберите файлы заново."));
            return editor(model, previous, subject, body, signatureId, rows, pasted, contactId, retained, retainInline);
        }
    }

    @GetMapping("/history")
    public String history(Model model) {
        model.addAttribute("entries", mail.history());
        model.addAttribute("batchLabels", BATCH);
        return "letters/history";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable UUID id, @RequestParam(required = false) Integer letter, HttpServletRequest request, Model model) {
        var batch = mail.get(id);
        message(model, batch, letter, request.getContextPath());
        model.addAttribute("batchLabel", BATCH.getOrDefault(batch.state(), batch.state()));
        model.addAttribute("progress", progress(batch));
        model.addAttribute("smtpLabels", SMTP);
        model.addAttribute("copyLabels", COPY);
        model.addAttribute("selectable", SELECTABLE);
        model.addAttribute("canStart",
                !"RUNNING".equals(batch.state()) && batch.letters().stream().anyMatch(m -> SELECTABLE.contains(m.smtpState())));
        return "letters/detail";
    }

    private void message(Model model, Batch batch, Integer number, String contextPath) {
        Letter shown = number == null
                ? batch.letters().getFirst()
                : batch.letters().stream().filter(m -> m.position() == number)
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Письмо не найдено"));
        model.addAttribute("batch", batch);
        model.addAttribute("shown", shown);
        model.addAttribute("attachments", batch.files().stream().filter(f -> !f.inlineImage()).toList());
        String html = shown.html();
        var image = batch.files().stream().filter(UniversalMailService.FileInfo::inlineImage).findFirst().orElse(null);
        if (image != null) {
            String imageUrl = contextPath + "/letters/" + batch.id() + "/image/" + image.position();
            html = html.replace("src=\"cid:" + UniversalLetterComposer.INLINE_CID + "\"", "src=\"" + imageUrl + "\"");
        }
        model.addAttribute("previewHtml", html);
    }

    @GetMapping("/{id}/messages/{number}")
    public String message(@PathVariable UUID id, @PathVariable int number, HttpServletRequest request, Model model) {
        message(model, mail.get(id), number, request.getContextPath());
        return "letters/parts :: message";
    }

    @GetMapping("/{id}/files/{number}")
    public ResponseEntity<byte[]> download(@PathVariable UUID id, @PathVariable int number) {
        var file = mail.download(id, number);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(file.contentType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.data());
    }

    @GetMapping("/{id}/image/{number}")
    public ResponseEntity<byte[]> image(@PathVariable UUID id, @PathVariable int number) {
        var batch = mail.get(id);
        if (batch.files().stream().noneMatch(f -> f.inlineImage() && f.position() == number)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var file = mail.download(id, number);
        if (!Set.of("image/jpeg", "image/png").contains(file.contentType())
                || !UniversalLetterComposer.INLINE_CID.equals(file.contentId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(file.contentType()))
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.data());
    }

    @PostMapping("/{id}/start")
    public String start(
            @PathVariable UUID id,
            @RequestParam long revision,
            @RequestParam(required = false) List<Integer> selected,
            RedirectAttributes redirect) {
        try {
            mail.start(id, revision, selected == null ? List.of() : selected);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BASE + id;
    }

    @PostMapping(value = "/{id}/next", headers = "!X-Letter-Progress")
    public String next(@PathVariable UUID id, @RequestParam long revision, RedirectAttributes redirect) {
        try {
            mail.next(id, revision);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BASE + id;
    }

    @PostMapping(value = "/{id}/next", headers = "X-Letter-Progress=1", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Progress advance(@PathVariable UUID id, @RequestParam long revision) {
        return progress(mail.next(id, revision));
    }

    @PostMapping("/{id}/stop")
    public String stop(@PathVariable UUID id, RedirectAttributes redirect) {
        try {
            mail.stop(id);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BASE + id;
    }

    @PostMapping("/{id}/copies/{number}")
    public String retryCopy(
            @PathVariable UUID id,
            @PathVariable int number,
            @RequestParam long revision,
            RedirectAttributes redirect) {
        try {
            mail.retryCopy(id, number, revision);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BASE + id;
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public String invalid(RuntimeException ex, RedirectAttributes redirect) {
        redirect.addFlashAttribute("errorMessage", ex.getMessage());
        return "redirect:/letters/history";
    }
}
