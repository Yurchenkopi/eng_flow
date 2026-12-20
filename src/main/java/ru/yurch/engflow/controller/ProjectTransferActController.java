package ru.yurch.engflow.controller;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.TransferActService;

@Controller
public class ProjectTransferActController {

    private final TransferActService transferActs;
    private final ProjectService projects;

    public ProjectTransferActController(TransferActService transferActs, ProjectService projects) {
        this.transferActs = transferActs;
        this.projects = projects;
    }

    @GetMapping("/projects/{projectId}/transfer-acts")
    public String list(@PathVariable Long projectId, Model model) {
        model.addAttribute("project", projects.findById(projectId));
        model.addAttribute("acts", transferActs.findByProject(projectId).stream().filter(
                doc -> ContractContext.includes(model, doc.getContractLineId()))
                .toList());
        return "transfer-acts/list";
    }

    @PostMapping("/projects/{projectId}/transfer-acts/delete-selected")
    public String deleteSelected(
            @PathVariable Long projectId,
            @RequestParam(required = false) java.util.List<Long> actIds,
            RedirectAttributes redirect) {
        try {
            transferActs.deleteSelected(projectId, actIds);
            redirect.addFlashAttribute("successMessage", "Выбранные акты удалены");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            redirect.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/projects/" + projectId + "/transfer-acts";
    }
}
