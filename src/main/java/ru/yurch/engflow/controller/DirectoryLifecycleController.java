package ru.yurch.engflow.controller;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.service.DirectoryLifecycleService;
import ru.yurch.engflow.service.DirectoryLifecycleService.Directory;

@Controller
@org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
public class DirectoryLifecycleController {

    private final DirectoryLifecycleService service;

    public DirectoryLifecycleController(DirectoryLifecycleService service) {
        this.service = service;
    }

    @PostMapping("/directories/{directory}/preview")
    public String preview(
            @PathVariable("directory") String directoryName,
            @RequestParam List<Long> ids,
            @RequestParam String action,
            @RequestParam(required = false) Long primary,
            @RequestParam(required = false) String returnTo,
            Model model) {
        Directory directory = Directory.valueOf(directoryName.toUpperCase(java.util.Locale.ROOT));
        model.addAttribute("directory", directory);
        model.addAttribute("ids", ids);
        model.addAttribute("action", action);
        model.addAttribute("returnTo", safeReturn(directory, returnTo));
        model.addAttribute("primary", primary == null && !ids.isEmpty() ? ids.getFirst() : primary);
        try {
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("Выберите записи");
            }
            var preview = "merge".equals(action)
                    ? service.mergePreview(directory, ids, primary == null ? ids.getFirst() : primary)
                    : service.preview(directory, ids);
            model.addAttribute("preview", preview);
            if ("merge".equals(action)) {
                model.addAttribute("properties", service.properties(directory, ids));
                model.addAttribute("fields", directory == Directory.ITEMS
                        ? Map.of("name", "Наименование", "designation", "Обозначение", "manufacturer_id", "Производитель",
                                "notes", "Примечание")
                        : Map.of("name", "Наименование", "short_name", "Краткое наименование", "inn", "ИНН", "notes", "Примечание"));
            }
        } catch (IllegalArgumentException exception) {
            model.addAttribute("error", exception.getMessage());
        }
        return "directories/confirmation";
    }

    @PostMapping("/directories/{directory}/execute")
    public String execute(
            @PathVariable("directory") String directoryName,
            @RequestParam List<Long> ids,
            @RequestParam String action,
            @RequestParam(required = false) Long primary,
            @RequestParam Map<String, String> parameters,
            @RequestParam(required = false) String returnTo,
            RedirectAttributes redirect) {
        Directory directory = Directory.valueOf(directoryName.toUpperCase(java.util.Locale.ROOT));
        try {
            switch (action) {
                case "delete" -> {
                    int count = service.deleteAvailable(directory, ids);
                    redirect.addFlashAttribute("successMessage", "Удалено записей: " + count + ". Заблокированные записи сохранены");
                }
                case "archive", "restore" -> {
                    service.archive(directory, ids, "archive".equals(action));
                    redirect.addFlashAttribute("successMessage", "Обработано записей: " + ids.size());
                }
                case "merge" -> {
                    if (primary == null) {
                        throw new IllegalArgumentException("Выберите основную запись");
                    }
                    service.merge(directory, ids, primary, parameters);
                    redirect.addFlashAttribute("successMessage", "Объединено записей: " + ids.size());
                }
                default -> throw new IllegalArgumentException("Неизвестное действие");
            }
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", exception instanceof IllegalArgumentException
                    ? exception.getMessage()
                    : "Операция отменена: зависимости изменились или возник конфликт данных. Обновите проверку");
        }
        return "redirect:" + safeReturn(directory, returnTo);
    }

    private String safeReturn(Directory directory, String value) {
        return value != null && (value.equals(directory.getPath()) || value.startsWith(directory.getPath() + "?"))
                && !value.contains("\r") && !value.contains("\n") ? value : directory.getPath();
    }
}
