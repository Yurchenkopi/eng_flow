package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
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
import ru.yurch.engflow.dto.CatalogItemForm;
import ru.yurch.engflow.service.CatalogItemFormService;
import ru.yurch.engflow.service.CatalogItemService;
import ru.yurch.engflow.service.ItemSupplierService;
import ru.yurch.engflow.service.MeasurementUnitService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectItemService;

@Controller
@RequestMapping("/catalog-items")
public class CatalogItemController {

    private final ru.yurch.engflow.security.AccessService access;
    private final CatalogItemService service;
    private final CatalogItemFormService forms;
    private final ProjectItemService projectItemService;
    private final ItemSupplierService itemSuppliers;
    private final OrganizationService organizations;
    private final MeasurementUnitService units;
    private final ru.yurch.engflow.service.CatalogItemAnalogService analogs;
    private final ru.yurch.engflow.service.ProjectCostCalculationService costs;

    public CatalogItemController(
            ru.yurch.engflow.security.AccessService access,
            CatalogItemService service,
            CatalogItemFormService forms,
            ProjectItemService projectItemService,
            ItemSupplierService itemSuppliers,
            OrganizationService organizations,
            MeasurementUnitService units,
            ru.yurch.engflow.service.CatalogItemAnalogService analogs,
            ru.yurch.engflow.service.ProjectCostCalculationService costs) {
        this.access = access;
        this.service = service;
        this.forms = forms;
        this.projectItemService = projectItemService;
        this.itemSuppliers = itemSuppliers;
        this.organizations = organizations;
        this.units = units;
        this.analogs = analogs;
        this.costs = costs;
    }

    @GetMapping
    public String list(
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "name") String sort,
            @RequestParam(defaultValue = "active") String archive,
            @RequestParam(defaultValue = "asc") String direction,
            Model model) {
        List<CatalogItem> items = service.findAllIncludingArchived(query, sort, direction).stream()
                .filter(item -> "all".equals(archive) || ("archived".equals(archive)
                        ? item.getArchivedAt() != null
                        : item.getArchivedAt() == null))
                .toList();
        model.addAttribute("archive", archive);
        model.addAttribute("items", items);
        model.addAttribute("usageCounts", projectItemService.catalogUsageCounts());
        model.addAttribute("query", query);
        model.addAttribute("sort", sort);
        model.addAttribute("direction", direction);
        return "catalog-items/list";
    }

    @GetMapping("/search")
    @ResponseBody
    public List<Map<String, Object>> autocomplete(@RequestParam String query) {
        return service.autocomplete(query).stream()
                .map(item -> Map.<String, Object>of("id", item.getId(), "designation",
                        item.getDesignation() == null ? "" : item.getDesignation(), "name", item.getName(), "manufacturer",
                        item.getManufacturer() == null ? "" : item.getManufacturer(), "unit", item.getUnit(),
                        "quantityStep", item.getQuantityStep().toPlainString()))
                .toList();
    }

    @GetMapping("/manufacturers")
    @ResponseBody
    public List<Map<String, Object>> manufacturers(@RequestParam String query, @RequestParam(defaultValue = "false") boolean all) {
        String normalized = ru.yurch.engflow.migration.ManufacturerMigration.normalize(query);
        return organizations.findAll().stream()
                .filter(o -> o.getArchivedAt() == null)
                .filter(o -> all || o.getRoles().contains(ru.yurch.engflow.model.OrganizationRole.MANUFACTURER))
                .filter(o -> ru.yurch.engflow.migration.ManufacturerMigration.normalize(o.getName()).contains(normalized)
                        || ru.yurch.engflow.migration.ManufacturerMigration.normalize(o.getShortName()).contains(normalized))
                .limit(30).map(o -> Map.<String, Object>of("id", o.getId(), "name", o.getName(),
                        "shortName", o.getShortName() == null ? "" : o.getShortName(), "canUse",
                        access.admin() || o.getRoles().contains(ru.yurch.engflow.model.OrganizationRole.MANUFACTURER)))
                .toList();
    }

    @GetMapping("/new")
    public String createForm(@RequestParam(required = false) Long projectId, Model model) {
        CatalogItemForm item = new CatalogItemForm();
        model.addAttribute("catalogItem", item);
        formData(model, "Новое изделие", projectId);
        return "catalog-items/form";
    }

    @PostMapping
    public String create(
            @Valid @ModelAttribute("catalogItem") CatalogItemForm catalogItem,
            BindingResult result,
            @RequestParam(required = false) Long projectId,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            formData(model, "Новое изделие", projectId);
            return "catalog-items/form";
        }
        CatalogItem saved;
        try {
            saved = forms.save(null, catalogItem);
        } catch (IllegalArgumentException exception) {
            result.reject("catalogItem", exception.getMessage());
            formData(model, "Новое изделие", projectId);
            return "catalog-items/form";
        }
        redirect.addFlashAttribute("successMessage", "Изделие создано");
        return projectId == null
                ? "redirect:/catalog-items"
                : "redirect:/projects/" + projectId + "/items/new?catalogItemId=" + saved.getId();
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long id, Model model) {
        var item = service.findById(id);
        model.addAttribute("item", item);
        var history = costs.priceHistory(id);
        model.addAttribute("priceHistory", history);
        model.addAttribute("priceChange", costs.priceChangePercent(history));
        model.addAttribute("suppliers", itemSuppliers.findByCatalogItem(id));
        model.addAttribute("analogs", forms.prepare(item).getAnalogIds().stream().map(service::findById).toList());
        return "catalog-items/details";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        model.addAttribute("catalogItem", forms.prepare(service.findById(id)));
        formData(model, "Редактирование изделия", null);
        return "catalog-items/form";
    }

    @GetMapping("/{id}/copy")
    public String copyForm(@PathVariable Long id, Model model) {
        model.addAttribute("catalogItem", forms.prepare(service.prepareCopy(id)));
        formData(model, "Копия изделия", null);
        return "catalog-items/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long id,
            @Valid @ModelAttribute("catalogItem") CatalogItemForm catalogItem,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            catalogItem.setId(id);
            formData(model, "Редактирование изделия", null);
            return "catalog-items/form";
        }
        try {
            forms.save(id, catalogItem);
        } catch (IllegalArgumentException exception) {
            result.reject("catalogItem", exception.getMessage());
            catalogItem.setId(id);
            formData(model, "Редактирование изделия", null);
            return "catalog-items/form";
        }
        redirect.addFlashAttribute("successMessage", "Изделие обновлено");
        return "redirect:/catalog-items";
    }

    private void formData(Model model, String title, Long projectId) {
        model.addAttribute("pageTitle", title);
        model.addAttribute("projectId", projectId);
        var current = (CatalogItemForm) model.getAttribute("catalogItem");
        Long currentUnit = current.getId() == null ? null : service.findById(current.getId()).getMeasurementUnit().getId();
        model.addAttribute("measurementUnits", units.findSelectable(currentUnit));
        var supplierChoices = new java.util.LinkedHashMap<Long, ru.yurch.engflow.model.Organization>();
        organizations.findSuppliers().forEach(o -> supplierChoices.put(o.getId(), o));
        if (current.getId() != null) {
            itemSuppliers.findByCatalogItem(current.getId()).forEach(r -> supplierChoices.put(r.getSupplier().getId(), r.getSupplier()));
        }
        model.addAttribute("availableSuppliers", supplierChoices.values());
        CatalogItemForm form = (CatalogItemForm) model.getAttribute("catalogItem");
        model.addAttribute("selectedAnalogs", form.getAnalogIds().stream().map(service::findById).toList());
        if (form.getManufacturerId() != null) {
            model.addAttribute("selectedManufacturer", organizations.findById(form.getManufacturerId()));
        }
    }
}
