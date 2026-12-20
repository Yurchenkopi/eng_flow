package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.SupplierDelivery;

public interface SupplierDeliveryRepository extends JpaRepository<SupplierDelivery, Long> {

    @EntityGraph(
            attributePaths = {
                    "procurement.contractLine.contract",
                    "procurement",
                    "procurement.project",
                    "procurement.supplier",
                    "lines.supplierInvoiceLine.supplierInvoice",
                    "lines",
                    "lines.procurementLine",
                    "lines.procurementLine.projectItem",
                    "lines.procurementLine.projectItem.catalogItem",
                    "lines.procurementLine.projectItem.catalogItem.measurementUnit"})
    List<SupplierDelivery> findByProcurementIdOrderByReceivedDateDescIdDesc(Long procurementId);

    @EntityGraph(
            attributePaths = {
                    "procurement.contractLine.contract",
                    "procurement",
                    "procurement.project",
                    "procurement.supplier",
                    "lines.supplierInvoiceLine.supplierInvoice",
                    "lines",
                    "lines.procurementLine",
                    "lines.procurementLine.projectItem",
                    "lines.procurementLine.projectItem.catalogItem",
                    "lines.procurementLine.projectItem.catalogItem.measurementUnit"})
    Optional<SupplierDelivery> findByIdAndProcurementId(Long id, Long procurementId);

    @EntityGraph(
            attributePaths = {
                    "procurement.contractLine.contract",
                    "procurement",
                    "procurement.project",
                    "procurement.supplier",
                    "lines.supplierInvoiceLine.supplierInvoice",
                    "lines",
                    "lines.procurementLine",
                    "lines.procurementLine.projectItem",
                    "lines.procurementLine.projectItem.catalogItem",
                    "lines.procurementLine.projectItem.catalogItem.measurementUnit"})
    @org.springframework.data.jpa.repository.Query("""
            select d from SupplierDelivery d where exists
            (select l.id from SupplierDeliveryLine l where l.delivery=d and l.supplierInvoiceLine.supplierInvoice.id=:invoice)
            order by d.procurement.id,d.receivedDate desc,d.id desc
            """)
    List<SupplierDelivery> history(Long invoice);
}
