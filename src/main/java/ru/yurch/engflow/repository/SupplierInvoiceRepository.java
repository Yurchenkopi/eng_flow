package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.yurch.engflow.model.SupplierInvoice;

public interface SupplierInvoiceRepository extends JpaRepository<SupplierInvoice, Long> {

    @EntityGraph(attributePaths = {"supplier"})
    @Query("select distinct invoice from SupplierInvoice invoice join SupplierInvoiceLine line "
            + "on line.supplierInvoice=invoice where line.procurementLine.procurement.id=:procurementId "
            + "order by invoice.invoiceDate desc,invoice.id desc")
    List<SupplierInvoice> findByProcurementId(@Param("procurementId") Long procurementId);

    @EntityGraph(attributePaths = {"supplier"})
    Optional<SupplierInvoice> findWithSupplierById(Long id);

    @EntityGraph(attributePaths = {"supplier"})
    List<SupplierInvoice> findBySupplierIdOrderByInvoiceDateDescIdDesc(Long supplierId);

    @EntityGraph(attributePaths = {"supplier"})
    @Query("select invoice from SupplierInvoice invoice where "
            + "(:query='' or lower(invoice.invoiceNumber) like lower(concat('%',:query,'%')) "
            + "or lower(invoice.supplier.name) like lower(concat('%',:query,'%')) "
            + "or lower(coalesce(invoice.supplier.shortName,'')) like lower(concat('%',:query,'%')) "
            + "or exists(select line.id from SupplierInvoiceLine line where line.supplierInvoice=invoice "
            + "and lower(line.procurementLine.procurement.project.designation) like lower(concat('%',:query,'%')))) "
            + "and (:supplierId is null or invoice.supplier.id=:supplierId) "
            + "and (:projectId is null or exists(select projectLine.id from SupplierInvoiceLine projectLine "
            + "where projectLine.supplierInvoice=invoice and projectLine.procurementLine.procurement.project.id=:projectId))")
    List<SupplierInvoice> search(
            @Param("query") String query,
            @Param("supplierId") Long supplierId,
            @Param("projectId") Long projectId,
            Sort sort);

    @Query("select count(distinct invoice.id) from SupplierInvoice invoice join SupplierInvoiceLine line "
            + "on line.supplierInvoice=invoice where line.procurementLine.procurement.id=:procurementId")
    long countByProcurementId(@Param("procurementId") Long procurementId);
}
