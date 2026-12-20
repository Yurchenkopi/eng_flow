package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.yurch.engflow.model.CatalogItem;

public interface CatalogItemRepository extends JpaRepository<CatalogItem, Long> {

    @EntityGraph(attributePaths = {"manufacturerOrganization", "measurementUnit", "itemSuppliers", "itemSuppliers.supplier"})
    List<CatalogItem> findByIdIn(java.util.Collection<Long> ids);

    @Override
    @EntityGraph(
            attributePaths = {
                    "manufacturerOrganization",
                    "manufacturerOrganization.roles",
                    "measurementUnit",
                    "itemSuppliers",
                    "itemSuppliers.supplier"})
    List<CatalogItem> findAll(Sort sort);

    @Override
    @EntityGraph(
            attributePaths = {
                    "manufacturerOrganization",
                    "manufacturerOrganization.roles",
                    "measurementUnit",
                    "itemSuppliers",
                    "itemSuppliers.supplier"})
    Optional<CatalogItem> findById(Long id);

    @EntityGraph(
            attributePaths = {
                    "manufacturerOrganization",
                    "manufacturerOrganization.roles",
                    "measurementUnit",
                    "itemSuppliers",
                    "itemSuppliers.supplier"})
    List<CatalogItem> findAllByOrderByNameAsc();

    @EntityGraph(
            attributePaths = {
                    "manufacturerOrganization",
                    "manufacturerOrganization.roles",
                    "measurementUnit",
                    "itemSuppliers",
                    "itemSuppliers.supplier"})
    @Query("""
            select item from CatalogItem item left join item.manufacturerOrganization maker
            where lower(coalesce(item.designation, '')) like lower(concat('%', :query, '%'))
               or lower(item.name) like lower(concat('%', :query, '%'))
               or lower(coalesce(item.manufacturer, '')) like lower(concat('%', :query, '%'))
               or lower(coalesce(maker.name, '')) like lower(concat('%', :query, '%'))
               or lower(coalesce(maker.shortName, '')) like lower(concat('%', :query, '%'))
               or exists (select relation.id from ItemSupplier relation where relation.catalogItem=item \
            and (lower(relation.supplier.name) like lower(concat('%', :query, '%')) \
            or lower(coalesce(relation.supplier.shortName,'')) like lower(concat('%', :query, '%'))))
            """)
    List<CatalogItem> search(@Param("query") String query, Sort sort);

    @EntityGraph(attributePaths = {"manufacturerOrganization", "manufacturerOrganization.roles", "measurementUnit"})
    @Query("""
            select item from CatalogItem item left join item.manufacturerOrganization maker
            where item.archivedAt is null and (lower(coalesce(item.designation, '')) like lower(concat('%', :query, '%'))
               or lower(item.name) like lower(concat('%', :query, '%'))
               or lower(coalesce(item.manufacturer, '')) like lower(concat('%', :query, '%'))
               or lower(coalesce(maker.name, '')) like lower(concat('%', :query, '%'))
               or lower(coalesce(maker.shortName, '')) like lower(concat('%', :query, '%'))
               or exists (select relation.id from ItemSupplier relation where relation.catalogItem=item \
            and (lower(relation.supplier.name) like lower(concat('%', :query, '%')) \
            or lower(coalesce(relation.supplier.shortName,'')) like lower(concat('%', :query, '%'))))
            ) order by case when lower(coalesce(item.designation, '')) = lower(:query) then 0 else 1 end,
                     item.name, item.designation
            """)
    List<CatalogItem> autocomplete(@Param("query") String query, Pageable pageable);
}
