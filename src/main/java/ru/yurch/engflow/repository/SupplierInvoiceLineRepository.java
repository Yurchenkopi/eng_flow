package ru.yurch.engflow.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import ru.yurch.engflow.model.SupplierInvoiceLine;

public interface SupplierInvoiceLineRepository extends JpaRepository<SupplierInvoiceLine, Long> {

    @EntityGraph(attributePaths = {"supplierInvoice", "procurementLine.procurement"})
    @Query("select l from SupplierInvoiceLine l where l.procurementLine.procurement.contractLine.id in :ids")
    List<SupplierInvoiceLine> findForContractLines(@Param("ids") Collection<Long> ids);

    @EntityGraph(
            attributePaths = {
                    "procurementLine.procurement.contractLine.contract",
                    "supplierInvoice",
                    "procurementLine",
                    "procurementLine.procurement",
                    "procurementLine.procurement.project",
                    "procurementLine.projectItem",
                    "procurementLine.projectItem.catalogItem",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    List<SupplierInvoiceLine> findBySupplierInvoiceIdOrderByIdAsc(Long supplierInvoiceId);

    @EntityGraph(
            attributePaths = {
                    "procurementLine.procurement.contractLine.contract",
                    "supplierInvoice",
                    "procurementLine",
                    "procurementLine.projectItem",
                    "procurementLine.projectItem.catalogItem",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("select line from SupplierInvoiceLine line where line.procurementLine.procurement.id=:procurementId "
            + "order by line.supplierInvoice.id,line.id")
    List<SupplierInvoiceLine> findByProcurementId(@Param("procurementId") Long procurementId);

    @EntityGraph(
            attributePaths = {
                    "procurementLine.procurement.contractLine.contract",
                    "supplierInvoice",
                    "supplierInvoice.supplier",
                    "procurementLine",
                    "procurementLine.procurement",
                    "procurementLine.procurement.supplier",
                    "procurementLine.procurement.project",
                    "procurementLine.projectItem",
                    "procurementLine.projectItem.catalogItem",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("select line from SupplierInvoiceLine line where line.supplierInvoice.id in :invoiceIds "
            + "order by line.supplierInvoice.id,line.procurementLine.procurement.project.designation,line.id")
    List<SupplierInvoiceLine> findForInvoices(@Param("invoiceIds") Set<Long> invoiceIds);

    @EntityGraph(
            attributePaths = {
                    "procurementLine.procurement.contractLine.contract",
                    "supplierInvoice",
                    "supplierInvoice.supplier",
                    "procurementLine",
                    "procurementLine.procurement",
                    "procurementLine.procurement.project",
                    "procurementLine.projectItem",
                    "procurementLine.projectItem.catalogItem",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("select line from SupplierInvoiceLine line where line.supplierInvoice.id=:invoiceId "
            + "and line.procurementLine.procurement.id=:procurementId order by line.id")
    List<SupplierInvoiceLine> findByInvoiceAndProcurement(
            @Param("invoiceId") Long invoiceId,
            @Param("procurementId") Long procurementId);

    boolean existsBySupplierInvoiceIdAndProcurementLineId(Long supplierInvoiceId, Long procurementLineId);

    boolean existsBySupplierInvoiceIdAndProcurementLineProcurementId(Long supplierInvoiceId, Long procurementId);

    java.util.Optional<SupplierInvoiceLine> findByIdAndSupplierInvoiceId(Long id, Long supplierInvoiceId);

    @Query(value = """
            select i.paid_date is not null from supplier_invoices i where exists
            (select 1 from supplier_invoice_lines l join procurement_lines p on p.id=l.procurement_line_id
            where l.supplier_invoice_id=i.id and p.procurement_id=:id) order by i.id for update
            """, nativeQuery = true)
    List<Boolean> lockPaymentStates(@Param("id") Long id);

    boolean existsByProcurementLineId(Long procurementLineId);

    void deleteBySupplierInvoiceId(Long supplierInvoiceId);

    @org.springframework.data.jpa.repository.Modifying
    @Query("delete from SupplierInvoiceLine line where line.procurementLine.procurement.id=:procurementId")
    void deleteByProcurementId(@Param("procurementId") Long procurementId);

    @org.springframework.data.jpa.repository.Modifying
    @Query("delete from SupplierInvoiceLine line where line.supplierInvoice.id=:invoiceId "
            + "and line.procurementLine.procurement.id=:procurementId")
    void deleteByInvoiceAndProcurement(@Param("invoiceId") Long invoiceId, @Param("procurementId") Long procurementId);

    @Query("select coalesce(sum(line.quantity),0) from SupplierInvoiceLine line where "
            + "line.procurementLine.id=:procurementLineId")
    BigDecimal allocatedByProcurementLine(@Param("procurementLineId") Long procurementLineId);

    @Query(value = """
            select i.id from supplier_invoices i where exists
            (select 1 from supplier_invoice_lines l where l.supplier_invoice_id=i.id and l.id in (:ids))
            order by i.id for update
            """, nativeQuery = true)
    List<Long> lockInvoicesForLines(@Param("ids") Collection<Long> ids);

    @Query("select l.id,l.quantity from SupplierInvoiceLine l where l.id in (:ids)")
    List<Object[]> currentLineQuantities(@Param("ids") Collection<Long> ids);

    @Query("select l.procurementLine.id,sum(l.quantity) from SupplierInvoiceLine l "
            + "where l.procurementLine.procurement.id=:procurementId group by l.procurementLine.id")
    List<Object[]> allocatedForProcurement(@Param("procurementId") Long procurementId);

    @Query("select coalesce(sum(line.quantity),0) from SupplierInvoiceLine line where "
            + "line.procurementLine.projectItem.id=:projectItemId and line.supplierInvoice.paymentSubmittedDate is "
            + "not null")
    BigDecimal orderedByProjectItem(@Param("projectItemId") Long projectItemId);

    @Query("select coalesce(sum(line.quantity),0) from SupplierInvoiceLine line where "
            + "line.procurementLine.procurement.id=:procurementId and line.supplierInvoice.paymentSubmittedDate is "
            + "not null")
    BigDecimal orderedByProcurement(@Param("procurementId") Long procurementId);

    @Query("select coalesce(sum(line.quantity),0) from SupplierInvoiceLine line where "
            + "line.procurementLine.id=:procurementLineId and line.supplierInvoice.paymentSubmittedDate is not null")
    BigDecimal orderedByProcurementLine(@Param("procurementLineId") Long procurementLineId);

    @Query("select coalesce(sum(line.quantity),0) from SupplierInvoiceLine line where "
            + "line.procurementLine.id=:procurementLineId and line.supplierInvoice.paymentSubmittedDate is not null "
            + "and line.supplierInvoice.id<>:supplierInvoiceId")
    BigDecimal orderedByProcurementLineExcludingInvoice(
            @Param("procurementLineId") Long procurementLineId,
            @Param("supplierInvoiceId") Long supplierInvoiceId);

    @EntityGraph(
            attributePaths = {
                    "procurementLine.procurement.contractLine.contract",
                    "supplierInvoice",
                    "supplierInvoice.supplier",
                    "procurementLine",
                    "procurementLine.projectItem",
                    "procurementLine.projectItem.catalogItem",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("select line from SupplierInvoiceLine line where line.procurementLine.procurement.project.id=:projectId "
            + "and line.procurementLine.projectItem.id in :projectItemIds order by line.procurementLine.projectItem.id, "
            + "case when line.supplierInvoice.invoiceDate is null then 1 else 0 end, "
            + "line.supplierInvoice.invoiceDate, line.supplierInvoice.id")
    List<SupplierInvoiceLine> findForProjectItems(
            @Param("projectId") Long projectId,
            @Param("projectItemIds") Collection<Long> projectItemIds);

    @EntityGraph(
            attributePaths = {
                    "supplierInvoice.supplier",
                    "procurementLine.procurement.project",
                    "procurementLine.procurement.contractLine.contract",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("""
            select l from SupplierInvoiceLine l where l.procurementLine.procurement.project.id in :projectIds
                and l.procurementLine.procurement.deletedAt is null
            order by l.supplierInvoice.invoiceDate desc,l.supplierInvoice.id desc,l.id desc
            """)
    List<SupplierInvoiceLine> findCostLinesForProjects(@Param("projectIds") Set<Long> projectIds);

    @EntityGraph(
            attributePaths = {
                    "supplierInvoice.supplier",
                    "procurementLine.procurement.project",
                    "procurementLine.procurement.contractLine.contract",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("""
            select l from SupplierInvoiceLine l where l.procurementLine.projectItem.catalogItem.id in :catalogIds
                and l.procurementLine.procurement.deletedAt is null and l.unitPrice is not null
                and l.supplierInvoice.invoiceDate is not null
            order by l.supplierInvoice.invoiceDate desc,l.supplierInvoice.id desc,l.id desc
            """)
    List<SupplierInvoiceLine> findPriceHistory(@Param("catalogIds") Set<Long> catalogIds);

    @EntityGraph(
            attributePaths = {
                    "supplierInvoice.supplier",
                    "procurementLine.procurement.project",
                    "procurementLine.procurement.contractLine.contract",
                    "procurementLine.projectItem.catalogItem.measurementUnit"})
    @Query("""
            select l from SupplierInvoiceLine l where l.procurementLine.projectItem.catalogItem.id in :catalogIds
                and l.procurementLine.procurement.deletedAt is null and l.unitPrice is not null
                and l.supplierInvoice.invoiceDate is not null
                and not exists (select newer.id from SupplierInvoiceLine newer
                    where newer.procurementLine.projectItem.catalogItem.id=l.procurementLine.projectItem.catalogItem.id
                      and newer.procurementLine.procurement.deletedAt is null and newer.unitPrice is not null
                      and (newer.supplierInvoice.invoiceDate > l.supplierInvoice.invoiceDate
                        or (newer.supplierInvoice.invoiceDate = l.supplierInvoice.invoiceDate and
                            (newer.supplierInvoice.id > l.supplierInvoice.id
                              or (newer.supplierInvoice.id=l.supplierInvoice.id and newer.id>l.id)))))
            """)
    List<SupplierInvoiceLine> findLatestCostPrices(@Param("catalogIds") Set<Long> catalogIds);

    @Query("""
            select l.procurementLine.projectItem.id, l.plannedDeliveryDate, l.supplierInvoice.paidDate, l.deliveryTermType
            from SupplierInvoiceLine l
            where l.procurementLine.procurement.project.id=:projectId and l.procurementLine.projectItem.id in :ids
              and l.plannedDeliveryDate is not null and l.supplierInvoice.paymentSubmittedDate is not null
              and l.quantity>(select coalesce(sum(d.quantity),0) from SupplierDeliveryLine d where d.supplierInvoiceLine=l)
            """)
    List<Object[]> outstandingDates(Long projectId, java.util.Collection<Long> ids);
}
