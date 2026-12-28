package ru.yurch.engflow.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.WebUtils;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.CatalogImportExcel;
import ru.yurch.engflow.service.CatalogImportExcel.Inspection;
import ru.yurch.engflow.service.CatalogImportExcel.Mapping;
import ru.yurch.engflow.service.CatalogImportExcel.SourceRow;
import ru.yurch.engflow.service.CatalogImportService;
import ru.yurch.engflow.service.CatalogImportService.Decision;

@Controller
@RequestMapping("/catalog-items/import")
public class CatalogImportController {

    private static final String WORKFLOW_KEY = CatalogImportController.class.getName() + ".workflow";
    private static final int MAX_FILES = 10;
    private static final long MAX_BATCH_BYTES = 30L * 1024 * 1024;
    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ROWS = 10_000;
    private static final long MAX_BATCH_TEXT = 10_000_000;
    private static final int MAX_SUPPLIERS_PER_GROUP = 50;
    private static final String START = "catalog-import/start";
    private static final String MAPPING = "catalog-import/mapping";

    private final CurrentUserService users;
    private final CatalogImportExcel excel;
    private final CatalogImportService imports;

    public CatalogImportController(CurrentUserService users, CatalogImportExcel excel, CatalogImportService imports) {
        this.users = users;
        this.excel = excel;
        this.imports = imports;
    }

    private record Uploaded(String fileName, byte[] bytes, Inspection inspection) {
    }

    private static final class Workflow {

        private final long owner;
        private final Instant expires = Instant.now().plusSeconds(1800);
        private String token = UUID.randomUUID().toString();
        private List<Uploaded> uploads;
        private List<SourceRow> rows;
        private List<String> files;
        private Map<String, Mapping> mappings = Map.of();
        private String version;

        private Workflow(long owner, List<Uploaded> uploads, List<String> files) {
            this.owner = owner;
            this.uploads = List.copyOf(uploads);
            this.files = List.copyOf(files);
        }
    }

    public record ConfirmRequest(String token, boolean confirmed, List<Decision> decisions) {
    }

    private long admin() {
        var actor = users.require();
        if (!actor.has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Импорт справочников доступен администратору");
        }
        return actor.id();
    }

    @GetMapping
    public String start(Model model) {
        admin();
        return startPage(model, null);
    }

    private String startPage(Model model, String error) {
        model.addAttribute("history", imports.history());
        if (error != null) {
            model.addAttribute("errorMessage", error);
        }
        return START;
    }

    @PostMapping
    public String upload(@RequestParam("files") List<MultipartFile> files, HttpSession session, Model model) {
        long owner = admin();
        if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
            return startPage(model, "Выберите от одного до десяти Excel-файлов");
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            try {
                long totalBytes = 0;
                var uploaded = new ArrayList<Uploaded>();
                var names = new LinkedHashSet<String>();
                var seenNames = new LinkedHashSet<String>();
                for (MultipartFile file : files) {
                    if (file == null || file.isEmpty() || file.getSize() > MAX_FILE_BYTES) {
                        throw new IllegalArgumentException("Каждый файл должен быть непустым и не более 10 МБ");
                    }
                    totalBytes += file.getSize();
                    if (totalBytes > MAX_BATCH_BYTES) {
                        throw new IllegalArgumentException("Общий размер файлов превышает 30 МБ");
                    }
                    String name = fileName(file.getOriginalFilename());
                    if (!seenNames.add(name.toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException("Файлы с одинаковыми именами необходимо переименовать перед загрузкой");
                    }
                    names.add(name);
                    byte[] bytes = file.getBytes();
                    uploaded.add(new Uploaded(name, bytes, excel.inspect(bytes, name)));
                }
                Workflow workflow = new Workflow(owner, uploaded, List.copyOf(names));
                session.setAttribute(WORKFLOW_KEY, workflow);
                return mappingPage(workflow, model, null, null);
            } catch (IOException exception) {
                return startPage(model, "Не удалось прочитать загруженный файл");
            } catch (IllegalArgumentException | IllegalStateException exception) {
                return startPage(model, exception.getMessage());
            }
        }
    }

    private static String fileName(String rawName) {
        if (rawName == null) {
            throw new IllegalArgumentException("У файла отсутствует имя");
        }
        String clean = rawName.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).strip();
        if (clean.isBlank() || clean.length() > 200 || clean.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Некорректное имя загруженного файла");
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".xlsx") && !lower.endsWith(".xls")) {
            throw new IllegalArgumentException("Поддерживаются только файлы .xlsx и .xls");
        }
        return clean;
    }

    private Workflow workflow(HttpSession session, long owner, String token) {
        var value = session.getAttribute(WORKFLOW_KEY);
        if (!(value instanceof Workflow active) || active.owner != owner || !active.expires.isAfter(Instant.now())
                || token == null || !active.token.equals(token)) {
            if (value instanceof Workflow expired && !expired.expires.isAfter(Instant.now())) {
                session.removeAttribute(WORKFLOW_KEY);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Сеанс импорта завершён или изменился. Загрузите файлы заново.");
        }
        return active;
    }

    private String mappingPage(Workflow workflow, Model model, List<Mapping> selected, String error) {
        List<Inspection> inspected = workflow.uploads.stream().map(Uploaded::inspection).toList();
        if (selected == null) {
            selected = inspected.stream().map(inspection -> {
                Mapping remembered = imports.rememberedMapping(inspection.signature());
                return remembered == null ? inspection.mapping() : remembered;
            }).toList();
        }
        model.addAttribute("inspections", inspected);
        model.addAttribute("mappings", selected);
        model.addAttribute("token", workflow.token);
        if (error != null) {
            model.addAttribute("errorMessage", error);
        }
        return MAPPING;
    }

    @PostMapping("/mapping")
    public String mapping(
            @RequestParam String token,
            @RequestParam List<Integer> headerRow,
            @RequestParam List<Integer> designation,
            @RequestParam List<Integer> name,
            @RequestParam List<Integer> quantity,
            @RequestParam List<Integer> supplier,
            @RequestParam(required = false) List<Integer> remember,
            HttpSession session,
            Model model,
            RedirectAttributes redirect) {
        long owner = admin();
        synchronized (WebUtils.getSessionMutex(session)) {
            Workflow active = workflow(session, owner, token);
            if (active.uploads == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Сопоставление уже принято");
            }
            int size = active.uploads.size();
            if (headerRow.size() != size || designation.size() != size || name.size() != size
                    || quantity.size() != size || supplier.size() != size
                    || java.util.stream.Stream.of(headerRow, designation, name, quantity, supplier)
                            .flatMap(List::stream).anyMatch(java.util.Objects::isNull)
                    || (remember != null && remember.stream().anyMatch(index -> index == null || index < 0 || index >= size))) {
                return mappingPage(active, model, null, "Укажите сопоставление для каждого файла");
            }
            List<Mapping> selected = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                selected.add(new Mapping(headerRow.get(i), designation.get(i), name.get(i),
                        quantity.get(i) == 0 ? null : quantity.get(i), supplier.get(i) == 0 ? null : supplier.get(i)));
            }
            try {
                var rows = new ArrayList<SourceRow>();
                long characters = 0;
                Map<String, Mapping> saved = new LinkedHashMap<>();
                for (int i = 0; i < size; i++) {
                    Uploaded file = active.uploads.get(i);
                    var mapping = selected.get(i);
                    var parsed = excel.read(file.bytes(), file.fileName(), mapping);
                    characters += parsed.stream().mapToLong(row -> (long) row.designation().length() + row.name().length()
                            + row.quantity().length() + row.supplier().length()).sum();
                    if (characters > MAX_BATCH_TEXT) {
                        throw new IllegalArgumentException("Слишком много текста в одной операции; разделите импорт на несколько операций");
                    }
                    rows.addAll(parsed);
                    if (rows.size() > MAX_ROWS) {
                        throw new IllegalArgumentException("В одной операции допускается до 10 000 исходных строк");
                    }
                    if (remember != null && remember.contains(i)) {
                        var old = saved.putIfAbsent(file.inspection().signature(), mapping);
                        if (old != null && !old.equals(mapping)) {
                            throw new IllegalArgumentException("Одинаковые заголовки: выберите одно сопоставление для запоминания");
                        }
                    }
                }
                if (rows.isEmpty()) {
                    throw new IllegalArgumentException("По выбранным столбцам не найдено ни одной позиции");
                }
                active.rows = List.copyOf(rows);
                active.mappings = Map.copyOf(saved);
                active.uploads = null;
                active.token = UUID.randomUUID().toString();
                redirect.addAttribute("token", active.token);
                return "redirect:/catalog-items/import/preview";
            } catch (IllegalArgumentException | IllegalStateException exception) {
                return mappingPage(active, model, selected, exception.getMessage());
            }
        }
    }

    @GetMapping("/preview")
    public String preview(@RequestParam String token, HttpSession session, Model model, RedirectAttributes redirect) {
        long owner = admin();
        synchronized (WebUtils.getSessionMutex(session)) {
            Workflow active = workflow(session, owner, token);
            if (active.rows == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Сначала сопоставьте столбцы");
            }
            var preview = imports.preview(active.rows);
            if (active.version != null && !active.version.equals(preview.version())) {
                // Invalidate a stale open tab if reference data changed.
                active.token = UUID.randomUUID().toString();
                active.version = preview.version();
                redirect.addAttribute("token", active.token);
                return "redirect:/catalog-items/import/preview";
            }
            active.version = preview.version();
            model.addAttribute("preview", preview);
            model.addAttribute("organizationLabels", preview.organizations().stream().collect(java.util.stream.Collectors.toMap(
                    CatalogImportService.OrganizationOption::id, organization -> organization.id() + " · " + organization.name())));
            model.addAttribute("token", active.token);
            return "catalog-import/preview";
        }
    }

    @PostMapping("/confirm")
    @org.springframework.web.bind.annotation.ResponseBody
    public ResponseEntity<Map<String, String>> confirm(
            @RequestBody ConfirmRequest request,
            HttpSession session,
            HttpServletRequest servlet) {
        long owner = admin();
        synchronized (WebUtils.getSessionMutex(session)) {
            Workflow active = workflow(session, owner, request.token());
            if (!request.confirmed() || active.rows == null || active.version == null) {
                return ResponseEntity.badRequest().body(Map.of("message", "Подтвердите проверенные данные перед импортом"));
            }
            if (request.decisions() == null || request.decisions().isEmpty() || request.decisions().size() > MAX_ROWS
                    || request.decisions().stream().anyMatch(d -> d == null || d.suppliers() == null
                            || d.suppliers().size() > MAX_SUPPLIERS_PER_GROUP)) {
                return ResponseEntity.badRequest().body(Map.of("message", "Некорректные данные строк импорта"));
            }
            try {
                var result = imports.commit(active.rows, request.decisions(), active.files, active.mappings, active.version);
                session.removeAttribute(WORKFLOW_KEY);
                return ResponseEntity.ok(Map.of("url", servlet.getContextPath() + "/catalog-items/import/history/" + result.id()));
            } catch (IllegalArgumentException | IllegalStateException exception) {
                return ResponseEntity.unprocessableContent().body(Map.of("message", exception.getMessage() == null
                        ? "Импорт не выполнен. Проверьте данные."
                        : exception.getMessage(),
                        "refreshUrl", servlet.getContextPath() + "/catalog-items/import/preview?token=" + active.token));
            } catch (org.springframework.dao.DataIntegrityViolationException exception) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message",
                        "Справочники изменились или данные нарушают ограничения. Импорт не выполнен. Обновите проверку.",
                        "refreshUrl", servlet.getContextPath() + "/catalog-items/import/preview?token=" + active.token));
            }
        }
    }

    @PostMapping("/cancel")
    public String cancel(@RequestParam String token, HttpSession session) {
        long owner = admin();
        synchronized (WebUtils.getSessionMutex(session)) {
            workflow(session, owner, token);
            session.removeAttribute(WORKFLOW_KEY);
        }
        return "redirect:/catalog-items/import";
    }

    @GetMapping("/history/{id}")
    public String history(@PathVariable long id, Model model) {
        admin();
        try {
            model.addAttribute("result", imports.historyEntry(id));
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Запись импорта не найдена", exception);
        }
        return "catalog-import/result";
    }
}
