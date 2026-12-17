package ru.yurch.engflow.service;

import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.dto.CatalogItemForm;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ItemSupplier;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.migration.ManufacturerMigration;

@Service
public class CatalogItemFormService {

    private final ru.yurch.engflow.security.AccessService access;

    private final CatalogItemService catalog;
    private final ItemSupplierService suppliers;
    private final CatalogItemAnalogService analogs;
    private final OrganizationService organizations;

    public CatalogItemFormService(
            ru.yurch.engflow.security.AccessService access,
            CatalogItemService catalog,
            ItemSupplierService suppliers,
            CatalogItemAnalogService analogs,
            OrganizationService organizations) {
        this.access = access;
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.analogs = analogs;
        this.organizations = organizations;
    }

    public CatalogItemForm prepare(CatalogItem item) {
        CatalogItemForm form = new CatalogItemForm();
        form.setId(item.getId());
        form.setArchivedAt(item.getArchivedAt());
        form.setDesignation(item.getDesignation());
        form.setName(item.getName());
        form.setManufacturer(item.getManufacturer());
        form.setManufacturerOrganization(item.getManufacturerOrganization());
        form.setManufacturerId(item.getManufacturerOrganization() == null ? null : item.getManufacturerOrganization().getId());
        form.setMeasurementUnit(item.getMeasurementUnit());
        form.setNotes(item.getNotes());
        if (item.getId() != null) {
            form.getSuppliers().addAll(suppliers.findByCatalogItem(item.getId()));
            form.getAnalogIds().addAll(analogs.analogs(item.getId()).stream().map(CatalogItem::getId).toList());
        }
        return form;
    }

    @Transactional
    public CatalogItem save(Long id, CatalogItemForm form) {
        if (form.getManufacturerId() != null) {
            Organization maker = organizations.selectable(form.getManufacturerId(),
                    id == null ? null : catalog.findById(id).getManufacturerOrganization());
            if (!maker.getRoles().contains(OrganizationRole.MANUFACTURER) && !access.admin()) {
                throw new org.springframework.security.access.AccessDeniedException(
                        "Роль производителя существующей организации добавляет администратор");
            }
            maker.getRoles().add(OrganizationRole.MANUFACTURER);
            form.setManufacturerOrganization(maker);
        } else if (form.getNewManufacturerName() != null && !form.getNewManufacturerName().isBlank()) {
            String name = ManufacturerMigration.normalize(form.getNewManufacturerName());
            String shortName = ManufacturerMigration.normalize(form.getNewManufacturerShortName());
            boolean exists = organizations.findAll().stream()
                    .anyMatch(o -> matches(o, name) || (!shortName.isEmpty() && matches(o, shortName)));
            if (exists) {
                throw new IllegalArgumentException("Такая организация уже существует. Выберите её в окне производителя");
            }
            Organization maker = new Organization();
            maker.setName(form.getNewManufacturerName().trim());
            maker.setShortName(form.getNewManufacturerShortName());
            maker.getRoles().add(OrganizationRole.MANUFACTURER);
            form.setManufacturerOrganization(organizations.create(maker));
        } else {
            form.setManufacturerOrganization(null);
        }
        java.util.Set<Long> retainedSuppliers = id == null
                ? java.util.Set.of()
                : suppliers.findByCatalogItem(id).stream().map(r -> r.getSupplier().getId()).collect(java.util.stream.Collectors.toSet());
        for (ItemSupplier input : form.getSuppliers()) {
            if (input.getSupplier() != null && input.getSupplier().getId() != null) {
                organizations.selectable(input.getSupplier().getId(),
                        retainedSuppliers.contains(input.getSupplier().getId()) ? input.getSupplier() : null);
            }
            if (input.getSupplierArticle() != null && input.getSupplierArticle().length() > 255) {
                throw new IllegalArgumentException("Артикул должен содержать не более 255 символов");
            }
        }
        Set<Long> selected = new HashSet<>();
        for (Long analog : form.getAnalogIds()) {
            if (analog == null || analog.equals(id) || !selected.add(analog)) {
                throw new IllegalArgumentException("Повторный аналог или ссылка на само изделие");
            }
            CatalogItem candidate = catalog.findById(analog);
            if (candidate.getArchivedAt() != null && (id == null || !analogs.areAnalogs(id, analog))) {
                throw new IllegalArgumentException("Аналог в архиве. Сначала восстановите его");
            }
        }
        if (form.getManufacturerOrganization() != null) {
            form.setManufacturer(null);
        }
        CatalogItem values = new CatalogItem();
        values.setDesignation(form.getDesignation());
        values.setName(form.getName());
        values.setMeasurementUnit(form.getMeasurementUnit());
        values.setManufacturer(form.getManufacturer());
        values.setManufacturerOrganization(form.getManufacturerOrganization());
        values.setNotes(form.getNotes());
        CatalogItem saved = id == null ? catalog.create(values) : catalog.update(id, values);
        if (id == null) {
            access.createdItem(saved.getId());
        }
        try {
            if (id != null) {
                for (ItemSupplier old : suppliers.findByCatalogItem(id)) {
                    suppliers.delete(id, old.getId());
                }
                // Flush removals before inserting the same unique supplier pair.
            }
            suppliers.flush();
            for (ItemSupplier input : form.getSuppliers()) {
                ItemSupplier relation = new ItemSupplier();
                relation.setSupplier(input.getSupplier());
                relation.setSupplierArticle(input.getSupplierArticle());
                relation.setNotes(input.getNotes());
                suppliers.create(saved.getId(), relation,
                        relation.getSupplier() != null && retainedSuppliers.contains(relation.getSupplier().getId()));
            }
            for (var relation : analogs.relations(saved.getId())) {
                if (!selected.remove(relation.other(saved.getId()).getId())) {
                    analogs.remove(saved.getId(), relation.getId());
                }
            }
            selected.forEach(analog -> analogs.add(saved.getId(), analog));
            return saved;
        } finally {
            if (id == null) {
                access.finishedItem(saved.getId());
            }
        }

    }

    private boolean matches(Organization organization, String name) {
        return ManufacturerMigration.normalize(organization.getName()).equals(name)
                || ManufacturerMigration.normalize(organization.getShortName()).equals(name);
    }
}
