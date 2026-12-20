package ru.yurch.engflow.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Contract;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.repository.ContractLineRepository;
import ru.yurch.engflow.repository.ContractRepository;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.security.CurrentUserService;

@Service
@Transactional(readOnly = true)
public class ContractService {

    public record Header(String number, LocalDate contractDate, Long customerId, String notes) {
    }

    public record Terms(Integer quantity, LocalDate dueDate) {
    }

    private final ContractRepository contracts;
    private final ContractLineRepository lines;
    private final OrganizationService organizations;
    private final ProjectService projects;
    private final AccessService access;
    private final CurrentUserService current;
    private final JdbcTemplate jdbc;

    public ContractService(
            ContractRepository contracts,
            ContractLineRepository lines,
            OrganizationService organizations,
            ProjectService projects,
            AccessService access,
            CurrentUserService current,
            JdbcTemplate jdbc) {
        this.contracts = contracts;
        this.lines = lines;
        this.organizations = organizations;
        this.projects = projects;
        this.access = access;
        this.current = current;
        this.jdbc = jdbc;
    }

    public List<ContractLine> forProject(Long projectId) {
        return lines.findByProjectIdOrderByContractContractDateDescIdDesc(projectId);
    }

    public List<Contract> candidates(Long projectId) {
        return contracts.candidates(projectId);
    }

    public List<ContractLine> details(Long id) {
        var rows = lines.findByContractIdOrderByProjectDesignationAsc(id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Договор не найден");
        }
        return rows;
    }

    public List<ContractLine> details(Long projectId, Long id) {
        var rows = lines.findByContractIdOrderByProjectDesignationAsc(id);
        member(rows, projectId);
        return rows;
    }

    private ContractLine member(List<ContractLine> rows, Long projectId) {
        return rows.stream().filter(l -> projectId.equals(l.getProject().getId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Договор не связан с проектом"));
    }

    private void lockCustomer(Long id) {
        if (id == null || jdbc.queryForList("select id from organizations where id=? for update", id).isEmpty()) {
            throw new IllegalArgumentException("Выберите заказчика");
        }
    }

    private Organization customer(Long id, Organization existing) {
        var org = organizations.selectable(id, existing);
        if (!org.getRoles().contains(OrganizationRole.CUSTOMER)) {
            throw new IllegalArgumentException("У организации отсутствует роль заказчика");
        }
        return org;
    }

    private List<ContractLine> lock(Long id, Long revision, boolean adding) {
        var versions = jdbc.queryForList("select revision from contracts where id=? for update", Long.class, id);
        if (versions.isEmpty() || !adding && !Objects.equals(versions.getFirst(), revision)) {
            throw new IllegalArgumentException("Договор изменён или удалён. Обновите страницу");
        }
        return lines.findByContractIdOrderByProjectDesignationAsc(id);
    }

    public static boolean draft(List<ContractLine> rows) {
        return !rows.isEmpty() && rows.stream().allMatch(l -> l.getStatus() == ContractStatus.DRAFT);
    }

    private Contract draftContract(List<ContractLine> rows) {
        if (!draft(rows)) {
            throw new IllegalArgumentException("Изменить можно только договор в подготовке");
        }
        return rows.getFirst().getContract();
    }

    @Transactional
    public Long create(Long projectId, Header header, Terms terms) {
        lockCustomer(header.customerId());
        var contract = new Contract(header.number(), header.contractDate(), customer(header.customerId(), null), header.notes(),
                current.require().id());
        var line = new ContractLine(contract, projects.findById(projectId), terms.quantity(), terms.dueDate());
        contracts.save(contract);
        lines.save(line);
        return contract.getId();
    }

    @Transactional
    public void attach(Long projectId, Long id, Terms terms) {
        var rows = lock(id, null, true);
        if (rows.stream().noneMatch(l -> l.getStatus() == ContractStatus.DRAFT || l.getStatus() == ContractStatus.ACTIVE)) {
            throw new IllegalArgumentException("Для добавления проекта нужен договор в подготовке или в работе");
        }
        var contract = rows.getFirst().getContract();
        if (contract.getCustomer().getArchivedAt() != null) {
            throw new IllegalArgumentException("Заказчик в архиве");
        }
        if (rows.stream().anyMatch(l -> projectId.equals(l.getProject().getId()))) {
            throw new IllegalArgumentException("Проект уже входит в договор");
        }
        lines.save(new ContractLine(contract, projects.findById(projectId), terms.quantity(), terms.dueDate()));
        contract.touch(current.require().id());
    }

    @Transactional
    public void change(Long projectId, Long id, Long revision, Header header) {
        // Directory merges also lock organizations before updating their contracts.
        lockCustomer(header.customerId());
        var rows = lock(id, revision, false);
        member(rows, projectId);
        if (!access.contract(id)) {
            throw new AccessDeniedException("Нужны права на все проекты договора");
        }
        var contract = draftContract(rows);
        contract.change(header.number(), header.contractDate(), customer(header.customerId(), contract.getCustomer()), header.notes(),
                current.require().id());
    }

    @Transactional
    public void revise(Long projectId, Long id, Long revision, Terms terms) {
        var row = member(lock(id, revision, false), projectId);
        row.revise(terms.quantity(), terms.dueDate());
        row.getContract().touch(current.require().id());
    }

    @Transactional
    public void delete(Long projectId, Long id, Long revision) {
        var rows = lock(id, revision, false);
        member(rows, projectId);
        var contract = draftContract(rows);
        lines.deleteAll(rows);
        contracts.delete(contract);
    }

    public record Edit(Long id, Long revision, String action, Integer units, LocalDate deadline,
            Long existing, String number, LocalDate date, Long customerId) {
    }

    public record Summary(long active, long completed, long draft, String customers) {

        public long total() {
            return active + completed;
        }
    }

    public List<ContractLine> all() {
        return lines.findAllByOrderByIdAsc();
    }

    public java.util.Map<Long, Summary> summaries() {
        return summaries(all());
    }

    public java.util.Map<Long, Summary> summaries(List<ContractLine> members) {
        var grouped = members.stream().collect(java.util.stream.Collectors.groupingBy(l -> l.getProject().getId()));
        var map = new java.util.HashMap<Long, Summary>();
        grouped.forEach((id, rows) -> map.put(id, new Summary(units(rows, ContractStatus.ACTIVE), units(rows, ContractStatus.COMPLETED),
                units(rows, ContractStatus.DRAFT), rows.stream().filter(l -> l.getStatus() != ContractStatus.CANCELLED)
                        .map(l -> l.getContract().getCustomer().getName()).distinct().collect(java.util.stream.Collectors.joining(", ")))));
        return map;
    }

    private long units(List<ContractLine> rows, ContractStatus status) {
        return rows.stream().filter(l -> l.getStatus() == status).mapToLong(ContractLine::getQuantity).sum();
    }

    @Transactional
    public ru.yurch.engflow.model.Project saveProject(Long id, ru.yurch.engflow.model.Project input, List<Edit> edits) {
        var project = id == null ? projects.create(input) : projects.update(id, input);
        Long pid = project.getId();
        if (edits == null) {
            return project;
        }
        for (var edit : edits.stream().filter(Objects::nonNull)
                .sorted(java.util.Comparator.comparing(e -> e.id() == null ? Long.MAX_VALUE : e.id())).toList()) {
            var terms = new Terms(edit.units(), edit.deadline());
            if (edit.id() == null) {
                if (edit.existing() != null) {
                    attach(pid, edit.existing(), terms);
                } else if (edit.units() != null || edit.customerId() != null || edit.date() != null || edit.deadline() != null ||
                        edit.number() != null && !edit.number().isBlank()) {
                    create(pid, new Header(edit.number(), edit.date(), edit.customerId(), null), terms);
                }
                continue;
            }
            var rows = lock(edit.id(), edit.revision(), false);
            var line = member(rows, pid);
            if (line.getStatus() != ContractStatus.DRAFT) {
                throw new IllegalArgumentException("Позиция уже в работе");
            }
            var header = line.getContract();
            if ("remove".equals(edit.action())) {
                if (rows.size() == 1 && !access.admin()) {
                    throw new AccessDeniedException("Последнюю позицию вместе с договором может удалить только администратор");
                }
                lines.delete(line);
                if (rows.size() == 1) {
                    contracts.delete(header);
                } else {
                    header.touch(current.require().id());
                }
                continue;
            }
            if (edit.number() != null && (!Objects.equals(edit.number(), header.getNumber()) ||
                    !Objects.equals(edit.date(), header.getContractDate())
                    || !Objects.equals(edit.customerId(), header.getCustomer().getId()))) {
                change(pid, edit.id(), edit.revision(), new Header(edit.number(), edit.date(), edit.customerId(), header.getNotes()));
            }
            if (!"activate".equals(edit.action()) && Objects.equals(edit.units(), line.getQuantity()) &&
                    line.getDueDate().equals(edit.deadline())) {
                continue;
            }
            line.revise(edit.units(), edit.deadline());
            if ("activate".equals(edit.action())) {
                line.activate();
            }
            header.touch(current.require().id());
        }
        return project;
    }
}
