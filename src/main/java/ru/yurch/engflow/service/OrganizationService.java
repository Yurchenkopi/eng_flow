package ru.yurch.engflow.service;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.repository.OrganizationRepository;

@Service
@Transactional(readOnly = true)
public class OrganizationService {

    private final OrganizationRepository organizationRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public OrganizationService(OrganizationRepository organizationRepository, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.organizationRepository = organizationRepository;
    }

    public List<Organization> findAll() {
        return organizationRepository.findAll();
    }

    public List<Organization> findCustomers() {
        return organizationRepository.findDistinctByRolesContainingOrderByNameAsc(OrganizationRole.CUSTOMER).stream()
                .filter(o -> o.getArchivedAt() == null).toList();
    }

    public List<Organization> findSuppliers() {
        return organizationRepository.findDistinctByRolesContainingOrderByNameAsc(OrganizationRole.SUPPLIER).stream()
                .filter(o -> o.getArchivedAt() == null).toList();
    }

    public List<Organization> choices(Organization current) {
        java.util.Map<Long, Organization> choices = new java.util.LinkedHashMap<>();
        findAll().stream().filter(o -> o.getArchivedAt() == null).forEach(o -> choices.put(o.getId(), o));
        if (current != null && current.getId() != null) {
            Organization persisted = findById(current.getId());
            choices.put(persisted.getId(), persisted);
        }
        return new java.util.ArrayList<>(choices.values());
    }

    public Organization selectable(Long id, Organization current) {
        Organization selected = findById(id);
        if (selected.getArchivedAt() != null && (current == null || !id.equals(current.getId()))) {
            throw new IllegalArgumentException("Организация в архиве. Сначала восстановите её");
        }
        return selected;
    }

    public Organization findDefaultTransferActManufacturer() {
        String name = "ООО «Вакуумная керамика»";
        List<Organization> matches = organizationRepository.findByNameIgnoreCaseOrShortNameIgnoreCase(name, name);
        return matches.size() == 1 && matches.getFirst().getArchivedAt() == null ? matches.getFirst() : null;
    }

    public Organization findById(Long id) {
        return organizationRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Организация не найдена: " + id));
    }

    @Transactional
    public Organization create(Organization organization) {
        organization.setId(null);
        return organizationRepository.save(organization);
    }

    @Transactional
    public Organization update(Long id, Organization values) {
        jdbc.queryForList("select id from organizations where id=? for update", id);
        Organization organization = findById(id);
        if (!values.getRoles().contains(OrganizationRole.CUSTOMER)
                && jdbc.queryForObject("select count(*) from contracts where customer_id=?", Long.class, id) > 0) {
            throw new IllegalArgumentException("Организация используется как заказчик договора");
        }
        if (!values.getRoles().contains(OrganizationRole.MANUFACTURER)
                && jdbc.queryForObject("select count(*) from catalog_items where manufacturer_id=?", Long.class, id) > 0) {
            throw new IllegalArgumentException("Организация используется как производитель изделия");
        }
        organization.setName(values.getName());
        organization.setShortName(values.getShortName());
        organization.setInn(values.getInn());
        organization.setNotes(values.getNotes());
        organization.setRoles(values.getRoles());
        return organizationRepository.save(organization);
    }
}
