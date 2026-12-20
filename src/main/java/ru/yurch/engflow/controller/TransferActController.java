package ru.yurch.engflow.controller;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;
import ru.yurch.engflow.service.TransferActService;

@Controller
@RequestMapping("/transfer-acts")
public class TransferActController {

    private final TransferActService service;
    private final ru.yurch.engflow.service.TransferActExportService exportService;
    private final ru.yurch.engflow.repository.ProjectItemAllocationRepository allocations;
    private final ru.yurch.engflow.repository.LaserCuttingItemRepository laserItems;
    private final ru.yurch.engflow.service.LaserCuttingService laserCutting;
    private final ru.yurch.engflow.service.OrganizationService organizations;

    public TransferActController(
            TransferActService service,
            ru.yurch.engflow.repository.ProjectItemAllocationRepository allocations,
            ru.yurch.engflow.repository.LaserCuttingItemRepository laserItems,
            ru.yurch.engflow.service.LaserCuttingService laserCutting,
            ru.yurch.engflow.service.OrganizationService organizations,
            ru.yurch.engflow.service.TransferActExportService exportService) {
        this.service = service;
        this.allocations = allocations;
        this.laserItems = laserItems;
        this.laserCutting = laserCutting;
        this.organizations = organizations;
        this.exportService = exportService;
    }

    @GetMapping
    public String list() {
        return "redirect:/projects";
    }

    @GetMapping("/new")
    public String createForm(
            @RequestParam Long projectId,
            @RequestParam(required = false) Long contractLineId,
            @RequestParam(required = false) List<Long> allocationIds,
            @RequestParam(required = false) List<Long> laserItemIds,
            Model model,
            RedirectAttributes redirect) {
        try {
            TransferAct act = service.prepare(projectId, allocationIds, laserItemIds, contractLineId);
            model.addAttribute("transferAct", act);
            formData(act, false, model);
            return "transfer-acts/form";
        } catch (IllegalArgumentException exception) {
            redirect.addFlashAttribute("errorMessage", errorMessage(exception));
            return "redirect:/projects/" + projectId + "/configuration";
        }
    }

    @PostMapping
    public String create(@Valid @ModelAttribute TransferAct transferAct, BindingResult result, Model model, RedirectAttributes redirect) {
        if (result.hasErrors()) {
            return invalidForm(transferAct, false, model);
        }
        try {
            TransferAct saved = service.create(transferAct);
            redirect.addFlashAttribute("successMessage", "Акт создан как черновик");
            return "redirect:/transfer-acts/" + saved.getId();
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("act", errorMessage(exception));
            return invalidForm(transferAct, false, model);
        }
    }

    @GetMapping("/{id}")
    public String details(@PathVariable Long id, Model model) {
        TransferAct act = service.findById(id);
        model.addAttribute("act", act);
        if (!act.isTransferred()) {
            var configurationSources = allocations
                    .findByProjectItemProjectIdOrderByIdAsc(act.getProject().getId()).stream()
                    .filter(value -> value.getProjectSubsection() != null
                            && service.remainingForAct(value, act.getId()).signum() > 0)
                    .toList();
            var laserSources = laserCutting.findItemsByProject(act.getProject().getId()).stream()
                    .filter(l -> l.getLaserCuttingOrder().getContractLineId().equals(act.getContractLineId()))
                    .filter(value -> service.remainingLaserForAct(value, act.getId()).signum() > 0).toList();
            java.util.Map<Long, java.math.BigDecimal> configurationTransferred = new java.util.LinkedHashMap<>();
            java.util.Map<Long, java.math.BigDecimal> configurationAvailable = new java.util.LinkedHashMap<>();
            for (var source : configurationSources) {
                configurationTransferred.put(source.getId(), service.transferred(source.getId(), act.getContractLineId()));
                configurationAvailable.put(source.getId(), service.remainingForAct(source, act.getId()));
            }
            java.util.Map<Long, java.math.BigDecimal> laserTransferred = new java.util.LinkedHashMap<>();
            java.util.Map<Long, java.math.BigDecimal> laserAvailable = new java.util.LinkedHashMap<>();
            for (var source : laserSources) {
                laserTransferred.put(source.getId(), laserCutting.transferred(source.getId()));
                laserAvailable.put(source.getId(), service.remainingLaserForAct(source, act.getId()));
            }
            model.addAttribute("configurationSources", configurationSources);
            model.addAttribute("configurationTransferred", configurationTransferred);
            model.addAttribute("configurationAvailable", configurationAvailable);
            model.addAttribute("laserSources", laserSources);
            model.addAttribute("laserTransferred", laserTransferred);
            model.addAttribute("laserAvailable", laserAvailable);
        }
        return "transfer-acts/details";
    }

    @GetMapping("/{id}/download.docx")
    public ResponseEntity<byte[]> downloadDocx(@PathVariable Long id) {
        TransferAct act = service.findById(id);
        return download(exportService.docx(act), MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"), act, "docx");
    }

    @GetMapping("/{id}/download.pdf")
    public ResponseEntity<byte[]> downloadPdf(@PathVariable Long id) {
        TransferAct act = service.findById(id);
        return download(exportService.pdf(act), MediaType.APPLICATION_PDF, act, "pdf");
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model, RedirectAttributes redirect) {
        TransferAct act = service.findById(id);
        if (act.isTransferred()) {
            redirect.addFlashAttribute("errorMessage", "Переданный акт нельзя редактировать");
            return "redirect:/transfer-acts/" + id;
        }
        model.addAttribute("transferAct", act);
        formData(act, true, model);
        return "transfer-acts/form";
    }

    @PostMapping("/{id}")
    public String update(
            @PathVariable Long id,
            @Valid @ModelAttribute TransferAct transferAct,
            BindingResult result,
            Model model,
            RedirectAttributes redirect) {
        if (result.hasErrors()) {
            return invalidForm(transferAct, true, model);
        }
        try {
            service.update(id, transferAct);
            redirect.addFlashAttribute("successMessage", "Акт обновлен");
            return "redirect:/transfer-acts/" + id;
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            result.reject("act", errorMessage(exception));
            return invalidForm(transferAct, true, model);
        }
    }

    @PostMapping("/{id}/finalize")
    public String finalizeAct(@PathVariable Long id, RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.finalizeAct(id), "Акт отмечен как переданный");
    }

    @PostMapping("/{id}/finalize/cancel")
    public String reopen(@PathVariable Long id, RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.reopen(id), "Акт возвращен в черновики");
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            Long projectId = service.findById(id).getProject().getId();
            service.delete(id);
            redirect.addFlashAttribute("successMessage", "Акт удален");
            return "redirect:/projects/" + projectId + "/transfer-acts";
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", errorMessage(exception));
            return "redirect:/transfer-acts/" + id;
        }
    }

    @PostMapping("/{id}/items/{itemId}/delete")
    public String removeItem(@PathVariable Long id, @PathVariable Long itemId, RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.removeItem(id, itemId), "Позиция удалена из акта");
    }

    @PostMapping("/{id}/items/delete-selected")
    public String removeItems(
            @PathVariable Long id,
            @RequestParam(required = false) List<Long> itemIds,
            RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.removeItems(id, itemIds), "Выбранные позиции удалены из акта");
    }

    @PostMapping("/{id}/items/laser")
    public String addLaserItem(
            @PathVariable Long id,
            @RequestParam Long laserItemId,
            @RequestParam java.math.BigDecimal quantity,
            RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.addLaserItem(id, laserItemId, quantity),
                "Позиция лазерной резки добавлена");
    }

    @PostMapping("/{id}/items/configuration")
    public String addConfigurationItem(
            @PathVariable Long id,
            @RequestParam Long allocationId,
            @RequestParam java.math.BigDecimal quantity,
            RedirectAttributes redirect) {
        return actAction(id, redirect, () -> service.addConfigurationItem(id, allocationId, quantity),
                "Позиция комплектации добавлена");
    }

    @PostMapping("/add-configuration")
    public String addConfigurationItems(
            @RequestParam Long projectId,
            @RequestParam Long actId,
            @RequestParam(required = false) List<Long> allocationIds,
            RedirectAttributes redirect) {
        return selectionAction(projectId, actId, "/projects/" + projectId + "/configuration", redirect,
                () -> service.addConfigurationItems(actId, projectId, allocationIds));
    }

    @PostMapping("/add-laser")
    public String addLaserItems(
            @RequestParam Long projectId,
            @RequestParam Long actId,
            @RequestParam(required = false) List<Long> laserItemIds,
            RedirectAttributes redirect) {
        return selectionAction(projectId, actId, "/projects/" + projectId + "/laser-cutting", redirect,
                () -> service.addLaserItems(actId, projectId, laserItemIds));
    }

    private String actAction(Long id, RedirectAttributes redirect, Runnable action, String message) {
        try {
            action.run();
            redirect.addFlashAttribute("successMessage", message);
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", errorMessage(exception));
        }
        return "redirect:/transfer-acts/" + id;
    }

    private String selectionAction(
            Long projectId,
            Long actId,
            String failurePath,
            RedirectAttributes redirect,
            Runnable action) {
        try {
            action.run();
            redirect.addFlashAttribute("successMessage", "Выбранные позиции добавлены в акт");
            return "redirect:/transfer-acts/" + actId;
        } catch (RuntimeException exception) {
            if (exception instanceof org.springframework.security.access.AccessDeniedException denied) {
                throw denied;
            }
            redirect.addFlashAttribute("errorMessage", errorMessage(exception));
            return "redirect:" + failurePath;
        }
    }

    private ResponseEntity<byte[]> download(byte[] content, MediaType type, TransferAct act, String extension) {
        String filename = "act-" + act.getNumber() + "-" + act.getYear() + "." + extension;
        return ResponseEntity.ok().contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .body(content);
    }

    private String invalidForm(TransferAct act, boolean editing, Model model) {
        hydrate(act);
        formData(act, editing, model);
        return "transfer-acts/form";
    }

    private void formData(TransferAct act, boolean editing, Model model) {
        model.addAttribute("editing", editing);
        model.addAttribute("organizations", organizations.choices(act.getManufacturerOrganization()));
        model.addAttribute("available",
                act.getItems().stream().filter(line -> line.getProjectItemAllocation() != null)
                        .collect(java.util.stream.Collectors.toMap(line -> line.getProjectItemAllocation().getId(),
                                line -> service.remaining(line.getProjectItemAllocation(), act), (left, right) -> left)));
        model.addAttribute("laserAvailable",
                act.getItems().stream().filter(line -> line.getLaserCuttingItem() != null)
                        .collect(java.util.stream.Collectors.toMap(line -> line.getLaserCuttingItem().getId(),
                                line -> laserCutting.remainingForAct(line.getLaserCuttingItem(), act.getId()),
                                (left, right) -> left)));
        if (act.getProject() != null && act.getProject().getId() != null) {
            model.addAttribute("laserItems",
                    laserCutting.findItemsByProject(act.getProject().getId()).stream()
                            .filter(l -> l.getLaserCuttingOrder().getContractLineId().equals(act.getContractLineId()))
                            .filter(item -> laserCutting.remainingForAct(item, act.getId()).signum() > 0).toList());
        }
    }

    private void hydrate(TransferAct act) {
        if (act.getProject() != null && act.getProject().getId() != null) {
            for (TransferActItem line : act.getItems()) {
                if (line.getProjectItemAllocation() != null && line.getProjectItemAllocation().getId() != null) {
                    line.setProjectItemAllocation(
                            allocations.findByIdAndProjectItemProjectId(line.getProjectItemAllocation().getId(), act.getProject().getId())
                                    .orElseThrow(() -> new IllegalArgumentException("Распределение не найдено")));
                }
                if (line.getLaserCuttingItem() != null && line.getLaserCuttingItem().getId() != null) {
                    line.setLaserCuttingItem(laserItems
                            .findByIdAndLaserCuttingOrderProjectId(line.getLaserCuttingItem().getId(), act.getProject().getId())
                            .orElseThrow(() -> new IllegalArgumentException("Позиция лазерной резки не найдена")));
                }
            }
        }
    }

    private String errorMessage(RuntimeException exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? "Не удалось выполнить операцию с актом. Проверьте заполнение полей"
                : message;
    }
}
