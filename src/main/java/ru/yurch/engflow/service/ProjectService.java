package ru.yurch.engflow.service;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.ProjectStatus;
import ru.yurch.engflow.repository.ProjectRepository;

@Service
@Transactional(readOnly = true)
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final OrganizationService organizations;
    private final ru.yurch.engflow.security.CurrentUserService current;
    private final ru.yurch.engflow.repository.AppUserRepository users;

    public ProjectService(
            ProjectRepository projectRepository,
            OrganizationService organizations,
            ru.yurch.engflow.security.CurrentUserService current,
            ru.yurch.engflow.repository.AppUserRepository users) {
        this.current = current;
        this.users = users;
        this.organizations = organizations;
        this.projectRepository = projectRepository;
    }

    public List<Project> findAll() {
        return projectRepository.findAllByOrderByDesignationAsc();
    }

    public List<Project> findRecent() {
        return projectRepository.findTop5ByOrderByCreatedAtDesc();
    }

    public Project findById(Long id) {
        return projectRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Проект не найден: " + id));
    }

    public long countAll() {
        return projectRepository.count();
    }

    public long countByStatus(ProjectStatus status) {
        return projectRepository.countByStatus(status);
    }

    @Transactional
    public Project create(Project project) {
        normalizeDesignation(project);
        if (projectRepository.existsByDesignation(project.getDesignation())) {
            throw new DuplicateProjectDesignationException(project.getDesignation());
        }
        if (project.getCustomer() != null && project.getCustomer().getId() != null) {
            project.setCustomer(organizations.selectable(project.getCustomer().getId(), null));
        }
        project.getResponsibleEngineers().clear();
        var actor = current.find();
        if (actor != null && !actor.has(ru.yurch.engflow.model.UserRole.ADMIN)) {
            if (!project.getResponsibleEngineerIds().isEmpty()) {
                throw new org.springframework.security.access.AccessDeniedException("Ответственных назначает администратор");
            }
            project.getResponsibleEngineers().add(users.findById(actor.id()).orElseThrow());
        } else {
            assignEngineers(project, project.getResponsibleEngineerIds());
        }
        project.setId(null);
        return projectRepository.save(project);
    }

    @Transactional
    public Project update(Long id, Project values) {
        Project project = findById(id);
        var actor = current.find();
        if (actor != null && !actor.has(ru.yurch.engflow.model.UserRole.ADMIN) && !values.getResponsibleEngineerIds().isEmpty()) {
            throw new org.springframework.security.access.AccessDeniedException("Ответственных назначает администратор");
        }
        if (actor != null && actor.has(ru.yurch.engflow.model.UserRole.ADMIN)) {
            assignEngineers(project, values.getResponsibleEngineerIds());
        }
        normalizeDesignation(values);
        if (projectRepository.existsByDesignationAndIdNot(values.getDesignation(), id)) {
            throw new DuplicateProjectDesignationException(values.getDesignation());
        }

        project.setDesignation(values.getDesignation());
        project.setName(values.getName());
        project.setModificationName(values.getModificationName());
        project.setCustomer(values.getCustomer() == null || values.getCustomer().getId() == null
                ? null
                : organizations.selectable(values.getCustomer().getId(), project.getCustomer()));
        project.setStatus(values.getStatus());
        project.setQuantity(values.getQuantity());
        project.setCompletionDate(values.getCompletionDate());
        project.setDescription(values.getDescription());
        project.setBasedOnProject(values.getBasedOnProject());
        return projectRepository.save(project);
    }

    private void assignEngineers(Project project, java.util.Set<Long> ids) {
        java.util.Set<AppUser> selected = new java.util.LinkedHashSet<>();
        for (Long id : ids) {
            var user = users.findById(id).orElseThrow(() -> new IllegalArgumentException("Инженер не найден"));
            if ((!user.isEnabled() || !user.getRoles().contains(ru.yurch.engflow.model.UserRole.LEAD_ENGINEER))
                    && project.getResponsibleEngineers().stream().noneMatch(existing -> existing.getId().equals(id))) {
                throw new IllegalArgumentException("Выберите активного ведущего инженера");
            }
            selected.add(user);
        }
        project.getResponsibleEngineers().clear();
        project.getResponsibleEngineers().addAll(selected);
    }

    private void normalizeDesignation(Project project) {
        if (project.getDesignation() != null) {
            project.setDesignation(project.getDesignation().trim());
        }
    }
}
