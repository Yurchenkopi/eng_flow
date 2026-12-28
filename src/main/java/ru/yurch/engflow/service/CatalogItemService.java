package ru.yurch.engflow.service;

import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.repository.CatalogItemRepository;

@Service
@Transactional(readOnly = true)
public class CatalogItemService {

    private final CatalogItemRepository repository;
    private final MeasurementUnitService units;
    private final OrganizationService organizations;

    public CatalogItemService(CatalogItemRepository repository, MeasurementUnitService units, OrganizationService organizations) {
        this.organizations = organizations;
        this.repository = repository;
        this.units = units;
    }

    public List<CatalogItem> findAll(String query) {
        return findAll(query, "name", "asc");
    }

    public List<CatalogItem> findAll(String query, String sort, String direction) {
        return findAllIncludingArchived(query, sort, direction).stream().filter(item -> item.getArchivedAt() == null).toList();
    }

    public List<CatalogItem> findAllIncludingArchived(String query, String sort, String direction) {
        Sort order = Sort.by(Sort.Direction.fromOptionalString(direction).orElse(Sort.Direction.ASC),
                "manufacturer".equals(sort) ? "name" : catalogSortProperty(sort));
        List<CatalogItem> items = new java.util.ArrayList<>(query == null || query.isBlank()
                ? repository.findAll(order)
                : repository.search(query.trim(), order));
        if ("manufacturer".equals(sort)) {
            java.util.Comparator<CatalogItem> comparator = java.util.Comparator.comparing(
                    item -> java.util.Objects.toString(item.getManufacturer(), ""), String.CASE_INSENSITIVE_ORDER);
            items.sort("desc".equalsIgnoreCase(direction) ? comparator.reversed() : comparator);
        }
        return items;
    }

    public List<CatalogItem> autocomplete(String query) {
        return query == null || query.isBlank() ? List.of() : repository.autocomplete(query.trim(), PageRequest.of(0, 15));
    }

    public CatalogItem findById(Long id) {
        return findOptional(id).orElseThrow(() -> new IllegalArgumentException("Изделие не найдено: " + id));
    }

    public java.util.Optional<CatalogItem> findOptional(Long id) {
        return repository.findById(id);
    }

    public void initializeSuppliers(java.util.Collection<Long> ids) {
        if (!ids.isEmpty()) {
            repository.findByIdIn(ids);
        }
    }

    @Transactional
    public CatalogItem create(CatalogItem item) {
        item.setId(null);
        if (item.getManufacturerOrganization() != null && item.getManufacturerOrganization().getId() != null) {
            item.setManufacturerOrganization(organizations.selectable(item.getManufacturerOrganization().getId(), null));
        }
        normalize(item, null);
        return repository.save(item);
    }

    public CatalogItem prepareCopy(Long id) {
        CatalogItem source = findById(id);
        CatalogItem copy = new CatalogItem();
        copy.setDesignation(source.getDesignation());
        copy.setName(source.getName());
        copy.setManufacturer(source.getManufacturer());
        copy.setManufacturerOrganization(source.getManufacturerOrganization());
        if (source.getMeasurementUnit().isActive()) {
            copy.setMeasurementUnit(source.getMeasurementUnit());
        }
        copy.setNotes(source.getNotes());
        return copy;
    }

    @Transactional
    public CatalogItem update(Long id, CatalogItem values) {
        CatalogItem item = findById(id);
        if (values.getManufacturerOrganization() != null && values.getManufacturerOrganization().getId() != null) {
            values.setManufacturerOrganization(
                    organizations.selectable(values.getManufacturerOrganization().getId(), item.getManufacturerOrganization()));
        }
        normalize(values, item.getMeasurementUnit());
        units.checkItemChange(id, item.getMeasurementUnit(), values.getMeasurementUnit());
        item.setDesignation(values.getDesignation());
        item.setName(values.getName());
        item.setManufacturer(values.getManufacturer());
        item.setManufacturerOrganization(values.getManufacturerOrganization());
        item.setMeasurementUnit(values.getMeasurementUnit());
        item.setNotes(values.getNotes());
        return repository.save(item);
    }

    private void normalize(CatalogItem item, ru.yurch.engflow.model.MeasurementUnit current) {
        item.setDesignation(trimToNull(item.getDesignation()));
        item.setName(item.getName() == null ? null : item.getName().trim());
        item.setManufacturer(trimToNull(item.getManufacturer()));
        if (item.getMeasurementUnit() == null || item.getMeasurementUnit().getId() == null) {
            throw new IllegalArgumentException("Укажите единицу измерения");
        }
        item.setMeasurementUnit(units.selectable(item.getMeasurementUnit().getId(), current));
    }

    private String trimToNull(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value.trim();
    }

    private String catalogSortProperty(String value) {
        return switch (value == null ? "" : value) {
            case "designation" -> "designation";
            case "manufacturer" -> "manufacturer";
            case "unit" -> "measurementUnit.name";
            default -> "name";
        };
    }
}
