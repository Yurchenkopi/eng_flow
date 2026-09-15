package ru.yurch.engflow.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.yurch.engflow.model.SupplierDelivery;

public interface SupplierDeliveryRepository extends JpaRepository<SupplierDelivery, Long> {

    @EntityGraph(
            attributePaths = {
                    "procurement",
                    "procurement.project",
                    "lines",
                    "lines.procurementLine",
                    "lines.procurementLine.projectItem",
                    "lines.procurementLine.projectItem.catalogItem",
                    "lines.procurementLine.projectItem.catalogItem.measurementUnit"})
    List<SupplierDelivery> findByProcurementIdOrderByReceivedDateDescIdDesc(Long procurementId);

    @EntityGraph(
            attributePaths = {
                    "procurement",
                    "procurement.project",
                    "lines",
                    "lines.procurementLine",
                    "lines.procurementLine.projectItem",
                    "lines.procurementLine.projectItem.catalogItem",
                    "lines.procurementLine.projectItem.catalogItem.measurementUnit"})
    Optional<SupplierDelivery> findByIdAndProcurementId(Long id, Long procurementId);

    void deleteByProcurementId(Long procurementId);
}
