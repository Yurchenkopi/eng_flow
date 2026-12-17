package ru.yurch.engflow.repository;

import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.yurch.engflow.model.SupplierDeliveryLine;

public interface SupplierDeliveryLineRepository extends JpaRepository<SupplierDeliveryLine, Long> {

    @Query("select coalesce(sum(l.quantity),0) from SupplierDeliveryLine l where l.supplierInvoiceLine.id=:id")
    BigDecimal receivedByInvoiceLine(Long id);

    @Query("""
            select l.supplierInvoiceLine.id,sum(l.quantity) from SupplierDeliveryLine l
            where l.supplierInvoiceLine.supplierInvoice.id in :ids group by l.supplierInvoiceLine.id
            """)
    java.util.List<Object[]> totals(java.util.Set<Long> ids);

    @Query("""
            select distinct l.supplierInvoice.id from SupplierInvoiceLine l
            where l.supplierInvoice.id in :ids and l.supplierInvoice.paidDate is not null
            and l.supplierInvoice.paymentSubmittedDate is not null
            and (:scope is null or l.procurementLine.procurement.id=:scope)
            and l.quantity > (select coalesce(sum(d.quantity),0) from SupplierDeliveryLine d where d.supplierInvoiceLine=l)
            """)
    java.util.Set<Long> openInvoices(java.util.Set<Long> ids, Long scope);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line "
            + "where line.procurementLine.id = :procurementLineId")
    BigDecimal receivedByProcurementLine(@Param("procurementLineId") Long procurementLineId);

    @Query("""
            select l.procurementLine.id,sum(l.quantity) from SupplierDeliveryLine l
            where l.procurementLine.id in :ids and (:excluded is null or l.delivery.id<>:excluded)
            group by l.procurementLine.id
            """)
    java.util.List<Object[]> receivedTotals(java.util.Set<Long> ids, Long excluded);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line "
            + "where line.procurementLine.projectItem.id = :projectItemId")
    BigDecimal receivedByProjectItem(@Param("projectItemId") Long projectItemId);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line where line.delivery.procurement.id = :procurementId")
    BigDecimal receivedByProcurement(@Param("procurementId") Long procurementId);
}
