package ru.yurch.engflow.controller;

import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.util.WebUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.MaintenanceGate;
import ru.yurch.engflow.service.MeasurementUnitService;
import ru.yurch.engflow.service.SystemBackupService;
import ru.yurch.engflow.service.SystemMaintenanceService;

@Controller
@RequestMapping("/system-settings")
public class SystemSettingsController {

    private static final String VIEW = "security/system-settings";
    private static final String UNITS = "redirect:/system-settings/units";
    private static final String BACKUPS = "redirect:/system-settings/backups";
    private static final String MAINTENANCE = "redirect:/system-settings/maintenance";
    private final CurrentUserService current;
    private final MeasurementUnitService units;
    private final SystemBackupService backups;
    private final SystemMaintenanceService maintenance;
    private final MaintenanceGate gate;

    public SystemSettingsController(
            CurrentUserService current,
            MeasurementUnitService units,
            SystemBackupService backups,
            SystemMaintenanceService maintenance,
            MaintenanceGate gate) {
        this.current = current;
        this.units = units;
        this.backups = backups;
        this.maintenance = maintenance;
        this.gate = gate;
    }

    private void requireAdmin() {
        if (!current.require().has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Настройки системы доступны только администратору.");
        }
    }

    @GetMapping
    public String home() {
        requireAdmin();
        return UNITS;
    }

    public record UnitDraft(Long id, String name, String fullName, String step, boolean active) {
    }

    @GetMapping("/units")
    public String units(@RequestParam(required = false) Long edit, @RequestParam(defaultValue = "false") boolean add, Model model) {
        requireAdmin();
        var rows = units.findAll();
        model.addAttribute("tab", "units");
        model.addAttribute("units", rows);
        if (!model.containsAttribute("draft")) {
            if (edit != null) {
                rows.stream().filter(unit -> edit.equals(unit.getId())).findFirst().ifPresentOrElse(
                        unit -> model.addAttribute("draft", draft(unit)),
                        () -> model.addAttribute("errorMessage", "Единица измерения не найдена."));
            } else if (add) {
                model.addAttribute("draft", new UnitDraft(null, "", "", "", true));
            }
        }
        return VIEW;
    }

    private static UnitDraft draft(MeasurementUnit unit) {
        return new UnitDraft(unit.getId(), unit.getName(), unit.getFullName(),
                unit.getQuantityStep().stripTrailingZeros().toPlainString().replace('.', ','), unit.isActive());
    }

    @PostMapping({"/units", "/units/{id}"})
    public String saveUnit(
            @PathVariable(required = false) Long id,
            @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "") String fullName,
            @RequestParam(defaultValue = "") String step,
            @RequestParam(defaultValue = "false") boolean active,
            RedirectAttributes redirect) {
        requireAdmin();
        try {
            String normalized = step.strip().replace(',', '.');
            if (!normalized.matches("[0-9]{1,15}(?:[.][0-9]{1,4})?")) {
                throw new IllegalArgumentException("Укажите положительный шаг: не более 15 цифр до запятой и четырёх после неё.");
            }
            units.save(id, name, fullName, new BigDecimal(normalized), active);
            redirect.addFlashAttribute("successMessage", "Единица измерения сохранена.");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
            redirect.addFlashAttribute("draft", new UnitDraft(id, limit(name, 30), limit(fullName, 120), limit(step, 20), active));
        }
        return UNITS;
    }

    private static String limit(String value, int length) {
        return value.substring(0, Math.min(value.length(), length));
    }

    @PostMapping("/units/{id}/delete")
    public String deleteUnit(@PathVariable long id, RedirectAttributes redirect) {
        requireAdmin();
        try {
            units.delete(id);
            redirect.addFlashAttribute("successMessage", "Неиспользуемая единица измерения удалена.");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return UNITS;
    }

    public record BackupRow(String name, LocalDateTime createdAt, String size, String status) {
    }

    private static BackupRow backupRow(SystemBackupService.Entry entry) {
        long size = entry.sizeBytes();
        String formatted = size < 1024
                ? size + " Б"
                : size < 1048576
                        ? String.format(Locale.forLanguageTag("ru"), "%.1f КиБ", size / 1024.0)
                        : String.format(Locale.forLanguageTag("ru"), "%.1f МиБ", size / 1048576.0);
        return new BackupRow(entry.name(), LocalDateTime.ofInstant(entry.createdAt(), ZoneId.systemDefault()), formatted, entry.status());
    }

    @GetMapping("/backups")
    public String backups(Model model) {
        requireAdmin();
        model.addAttribute("tab", "backups");
        model.addAttribute("backupConfig", backups.configurationStatus());
        try {
            model.addAttribute("backups", backups.list().stream().map(SystemSettingsController::backupRow).toList());
        } catch (IllegalStateException ex) {
            model.addAttribute("backups", List.of());
            model.addAttribute("backupListError", "Список копий недоступен. Проверьте настройки и права на каталог.");
        }
        return VIEW;
    }

    @PostMapping("/backups/create")
    public String createBackup(RedirectAttributes redirect) {
        requireAdmin();
        try {
            var entry = gate.exclusive(backups::create);
            if (entry == null || !"SUCCESS".equals(entry.status())) {
                throw new IllegalStateException("Создание резервной копии не подтверждено.");
            }
            redirect.addFlashAttribute("successMessage", "Резервная копия создана: " + entry.name());
        } catch (IllegalStateException | IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return BACKUPS;
    }

    private static final String REVIEW = SystemSettingsController.class.getName() + ".review";

    private record Review(String token, List<SystemMaintenanceService.CountRow> counts) {
    }

    @GetMapping("/maintenance")
    public String maintenance(HttpSession session, Model model) {
        requireAdmin();
        model.addAttribute("tab", "maintenance");
        model.addAttribute("history", maintenance.history());
        try {
            var review = new Review(UUID.randomUUID().toString(), List.copyOf(maintenance.preview()));
            synchronized (WebUtils.getSessionMutex(session)) {
                session.setAttribute(REVIEW, review);
            }
            model.addAttribute("counts", review.counts());
            model.addAttribute("reviewToken", review.token());
        } catch (IllegalStateException ex) {
            session.removeAttribute(REVIEW);
            model.addAttribute("previewError", "Не удалось проверить состав рабочих данных. Очистка недоступна.");
        }
        return VIEW;
    }

    @PostMapping("/maintenance/clear")
    public String clear(
            @RequestParam(defaultValue = "") String password,
            @RequestParam(defaultValue = "") String confirmation,
            @RequestParam(defaultValue = "") String reviewToken,
            HttpSession session,
            RedirectAttributes redirect) {
        requireAdmin();
        Review review;
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!(session.getAttribute(REVIEW) instanceof Review pending) || !pending.token().equals(reviewToken)) {
                redirect.addFlashAttribute("errorMessage", "Подтверждение устарело. Сверьте актуальный список и повторите.");
                return MAINTENANCE;
            }
            review = pending;
            session.removeAttribute(REVIEW);
        }
        try {
            var operation = maintenance.clean(password, confirmation, review.counts());
            redirect.addFlashAttribute("SUCCESS".equals(operation.status()) ? "successMessage" : "errorMessage", operation.message());
        } catch (IllegalStateException | IllegalArgumentException ex) {
            redirect.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return MAINTENANCE;
    }
}
