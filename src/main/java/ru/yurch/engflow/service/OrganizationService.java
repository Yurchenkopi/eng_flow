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

    public OrganizationService(OrganizationRepository organizationRepository) {
        this.organizationRepository = organizationRepository;
    }

    public List<Organization> findAll() {
        return organizationRepository.findAll();
    }

    public List<Organization> findCustomers() {
        return organizationRepository.findDistinctByRolesContainingOrderByNameAsc(OrganizationRole.CUSTOMER);
    }

    public List<Organization> findSuppliers() {
        return organizationRepository.findDistinctByRolesContainingOrderByNameAsc(OrganizationRole.SUPPLIER);
    }

    public Organization findDefaultTransferActManufacturer() {
        String name = "ООО «Вакуумная керамика»";
        List<Organization> matches = organizationRepository.findByNameIgnoreCaseOrShortNameIgnoreCase(name, name);
        return matches.size() == 1 ? matches.get(0) : null;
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
        Organization organization = findById(id);
        organization.setName(values.getName());
        organization.setShortName(values.getShortName());
        organization.setInn(values.getInn());
        organization.setNotes(values.getNotes());
        organization.setRoles(values.getRoles());
        return organizationRepository.save(organization);
    }
}
