package ru.yurch.engflow.controller;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.service.ContractService;

@ControllerAdvice(
        assignableTypes = {
                ProjectConfigurationController.class,
                ContractController.class,
                ProcurementController.class,
                LaserCuttingController.class,
                ProjectTransferActController.class,
                MaterialTransferController.class})
public class ContractContext {

    private final ContractService contracts;

    public ContractContext(ContractService contracts) {
        this.contracts = contracts;
    }

    @ModelAttribute
    void context(
            @PathVariable(required = false) Long projectId,
            @RequestParam(required = false) Long contractLineId,
            @RequestParam(required = false) String contractLineIds,
            @RequestParam(required = false) Boolean preliminary,
            Model model) {
        if (projectId == null) {
            return;
        }
        if (Boolean.TRUE.equals(preliminary)) {
            model.addAttribute("preliminary", true);
        }
        List<ContractLine> members = contracts.forProject(projectId);
        List<ContractLine> active = active(members);
        model.addAttribute("activeLines", active);
        model.addAttribute("contextMembers", members);
        if (contractLineIds != null) {
            List<ContractLine> selected = select(active, contractLineIds);
            populate(model, active, selected, true);
            return;
        }
        if (contractLineId != null && contractLineId != 0) {
            List<ContractLine> selected = contractLineId == -1 ? active : select(active, contractLineId.toString());
            populate(model, active, selected, true);
            return;
        }
        model.addAttribute("scopeSuffix", "");
        model.addAttribute("scopeLabel", "На одну установку");
    }

    static List<ContractLine> active(List<ContractLine> members) {
        return members.stream().filter(l -> l.getStatus() == ContractStatus.ACTIVE).toList();
    }

    static List<ContractLine> select(List<ContractLine> eligible, String ids) {
        if (ids == null) {
            return eligible;
        }
        Set<Long> selected = new LinkedHashSet<>();
        if (!ids.isBlank()) {
            try {
                Arrays.stream(ids.split(",")).map(String::strip).map(Long::valueOf).forEach(selected::add);
            } catch (NumberFormatException exception) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Некорректный выбор договоров");
            }
        }
        var result = eligible.stream().filter(l -> selected.contains(l.getId())).toList();
        if (result.size() != selected.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Выбранная позиция не входит в текущий контекст");
        }
        return result;
    }

    static void populate(Model model, List<ContractLine> eligible, List<ContractLine> selected, boolean project) {
        Set<Long> ids = selected.stream().map(ContractLine::getId).collect(Collectors.toCollection(LinkedHashSet::new));
        String value = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        long units = selected.stream().mapToLong(ContractLine::getQuantity).sum();
        String label = selected.isEmpty()
                ? "Ничего не выбрано"
                : selected.size() == eligible.size()
                        ? (project ? "Все действующие договоры" : "Все действующие проекты")
                        : selected.size() == 1
                                ? (project
                                        ? "Договор № " + selected.getFirst().getContract().getNumber()
                                        : selected.getFirst().getProject().getDesignation())
                                : "Выбрано " + selected.size() + " из " + eligible.size();
        model.addAttribute("selectedLines", selected);
        model.addAttribute("selectedIds", ids);
        model.addAttribute("scopeValue", value);
        model.addAttribute("scopeSuffix", selected.size() == 1 && project
                ? "?contractLineId=" + value
                : "?contractLineIds=" + value);
        model.addAttribute("scopeLabel", label + " · " + units + " уст.");
        model.addAttribute("scopeTitle", !selected.isEmpty() && selected.size() == eligible.size()
                ? (project ? "Все договоры" : "Все проекты")
                : label);
        model.addAttribute("scopeUnits", units);
        model.addAttribute("scopeId", selected.size() == 1 ? selected.getFirst().getId() : null);
    }

    static boolean includes(Model model, Long id) {
        return !(model.getAttribute("selectedIds") instanceof Set<?> ids) || ids.contains(id);
    }
}
