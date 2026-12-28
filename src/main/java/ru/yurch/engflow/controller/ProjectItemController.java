package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ProjectAssembly;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.service.CatalogItemAnalogService;
import ru.yurch.engflow.service.CatalogItemService;
import ru.yurch.engflow.service.ProjectAssemblyService;
import ru.yurch.engflow.service.ProjectItemService;
import ru.yurch.engflow.service.ProjectService;

@Controller
@RequestMapping("/projects/{projectId}/items")
public class ProjectItemController {

    private final ProjectItemService service;
    private final ProjectService projectService;
    private final CatalogItemService catalogService;
    private final ProjectAssemblyService assemblyService;
    private final CatalogItemAnalogService analogs;

    public ProjectItemController(
            ProjectItemService service,
            ProjectService projectService,
            CatalogItemService catalogService,
            ProjectAssemblyService assemblyService,
            CatalogItemAnalogService analogs) {
        this.service = service;
        this.projectService = projectService;
        this.catalogService = catalogService;
        this.assemblyService = assemblyService;
        this.analogs = analogs;
    }

    @ModelAttribute("configurationReturn")
    public String configurationReturn(@PathVariable Long projectId, @RequestParam(required = false) String configurationReturn) {
        String base = "/projects/" + projectId + "/configuration";
        if (configurationReturn == null) {
            return base;
        }
        try {
            URI uri = URI.create(configurationReturn);
            if (!uri.isAbsolute() && uri.getRawAuthority() == null && uri.getRawFragment() == null && base.equals(uri.getRawPath())) {
                return uri.toASCIIString();
            }
        } catch (IllegalArgumentException ex) {
            return base;
        }
        return base;
    }

    @GetMapping("/new")
    public String createForm(@PathVariable Long projectId, @RequestParam(required = false) Long catalogItemId, Model model) {
        if (catalogItemId != null) {
            var existing = service.findExisting(projectId, catalogItemId);
            if (existing.isPresent()) {
                return "redirect:/projects/" + projectId + "/items/" + existing.get().getId() + "/edit?alreadyExists";
            }
        }
        ProjectItem item = new ProjectItem();
        item.setCatalogItem(catalogItemId == null ? new CatalogItem() : catalogService.findById(catalogItemId));
        item.getAllocations().add(blankAllocation());
        model.addAttribute("projectItem", item);
        formData(projectId, model, "Добавление изделия");
        return "project-items/form";
    }

    @PostMapping
    public String create(
            @PathVariable Long projectId,
            @Valid @ModelAttribute ProjectItem projectItem,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            formData(projectId, model, "Добавление изделия");
            return "project-items/form";
        }
        try {
            service.create(projectId, projectItem);
        } catch (ProjectItemService.DuplicateProjectItemException exception) {
            redirect.addFlashAttribute("successMessage", "Изделие уже есть в комплектации — открыто существующее распределение");
            return "redirect:/projects/" + projectId + "/items/" + exception.getExistingId() + "/edit";
        } catch (IllegalArgumentException exception) {
            result.reject("invalidReferences", exception.getMessage());
            formData(projectId, model, "Добавление изделия");
            return "project-items/form";
        }
        redirect.addFlashAttribute("successMessage", "Изделие добавлено в комплектацию");
        return "redirect:/projects/" + projectId + "/configuration";
    }

    @GetMapping("/existing")
    @ResponseBody
    public java.util.Map<String, Object> existing(@PathVariable Long projectId, @RequestParam Long catalogItemId) {
        return service
                .findExisting(projectId, catalogItemId).<java.util.Map<String, Object>>map(item -> java.util.Map.of(
                        "exists", true,
                        "itemId", item.getId(),
                        "quantity", item.getRequiredQuantity().stripTrailingZeros().toPlainString(),
                        "unit", item.getCatalogItem().getUnit(),
                        "url", "/projects/" + projectId + "/items/" + item.getId() + "/edit?alreadyExists=1"))
                .orElseGet(() -> java.util.Map.of("exists", false));
    }

    @GetMapping("/{id}/edit")
    public String editForm(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @RequestParam(required = false) String alreadyExists,
            Model model) {
        ProjectItem item = service.findByProjectAndId(projectId, id);
        item.getAllocations().forEach(a -> {
            if (a.getProjectAssembly() == null) {
                a.setProjectAssembly(new ProjectAssembly());
            }
        });
        if (alreadyExists != null) {
            model.addAttribute("successMessage", "Изделие уже есть в комплектации — отредактируйте его распределение");
        }
        model.addAttribute("projectItem", item);
        formData(projectId, model, "Редактирование позиции");
        return "project-items/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long projectId,
            @PathVariable Long id,
            @Valid @ModelAttribute ProjectItem projectItem,
            BindingResult result,
            @RequestParam(defaultValue = "false") boolean mergeConfirmed,
            @ModelAttribute("configurationReturn") String returnUrl,
            Model model,
            RedirectAttributes redirect) {
        projectItem.setId(id);
        if (result.hasErrors()) {
            formData(projectId, model, "Редактирование позиции");
            return "project-items/form";
        }
        try {
            ProjectItem saved = service.update(projectId, id, projectItem, mergeConfirmed);
            if (!saved.getId().equals(id)) {
                redirect.addFlashAttribute("successMessage", "Позиции объединены, количество и распределения суммированы");
                return "redirect:" + returnUrl;
            }
        } catch (ProjectItemService.MergeConfirmationRequiredException exception) {
            result.reject("mergeConfirmation", exception.getMessage());
            model.addAttribute("mergeConfirmationRequired", true);
            formData(projectId, model, "Редактирование позиции");
            return "project-items/form";
        } catch (IllegalArgumentException exception) {
            result.reject("invalidReferences", exception.getMessage());
            formData(projectId, model, "Редактирование позиции");
            return "project-items/form";
        }
        redirect.addFlashAttribute("successMessage", "Позиция обновлена");
        return "redirect:" + returnUrl;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long projectId, @PathVariable Long id, RedirectAttributes redirect) {
        try {
            java.math.BigDecimal removed = service.delete(projectId, id);
            redirect.addFlashAttribute("successMessage", "Из комплектации удалено: " + removed.stripTrailingZeros().toPlainString());
        } catch (IllegalStateException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/projects/" + projectId + "/configuration";
    }

    private void formData(Long projectId, Model model, String title) {
        model.addAttribute("project", projectService.findById(projectId));
        model.addAttribute("assemblies", assemblyService.findByProject(projectId));
        model.addAttribute("pageTitle", title);
        ProjectItem item = (ProjectItem) model.getAttribute("projectItem");
        // A rejected POST carries only the catalog ID, not its trusted measurement
        // unit.
        if (item != null && item.getCatalogItem() != null && item.getCatalogItem().getId() != null
                && model.containsAttribute(BindingResult.MODEL_KEY_PREFIX + "projectItem")) {
            item.setCatalogItem(catalogService.findOptional(item.getCatalogItem().getId()).orElseGet(CatalogItem::new));
        }
        model.addAttribute("editing", item != null && item.getId() != null);
        model.addAttribute("hasAnalogs", item != null && item.getId() != null && item.getCatalogItem() != null
                && item.getCatalogItem().getId() != null && !analogs.analogs(item.getCatalogItem().getId()).isEmpty());
    }

    @PostMapping("/delete-selected")
    public String deleteSelected(
            @PathVariable Long projectId,
            @RequestParam(required = false) java.util.List<Long> itemIds,
            RedirectAttributes redirect) {
        try {
            int count = service.deleteSelected(projectId, itemIds);
            redirect.addFlashAttribute("successMessage", "Обработано позиций: " + count
                    + ". Количество, включенное в закупки, сохранено.");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/projects/" + projectId + "/configuration";
    }

    private ProjectItemAllocation blankAllocation() {
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectAssembly(new ProjectAssembly());
        return allocation;
    }
}
