package ru.yurch.engflow.repository;

import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.yurch.engflow.model.SupplierDeliveryLine;

public interface SupplierDeliveryLineRepository extends JpaRepository<SupplierDeliveryLine, Long> {

    void deleteByDeliveryProcurementId(Long procurementId);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line "
            + "where line.procurementLine.id = :procurementLineId")
    BigDecimal receivedByProcurementLine(@Param("procurementLineId") Long procurementLineId);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line "
            + "where line.procurementLine.id = :procurementLineId "
            + "and line.delivery.id <> :deliveryId")
    BigDecimal receivedByProcurementLineExcludingDelivery(
            @Param("procurementLineId") Long procurementLineId,
            @Param("deliveryId") Long deliveryId);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line "
            + "where line.procurementLine.projectItem.id = :projectItemId")
    BigDecimal receivedByProjectItem(@Param("projectItemId") Long projectItemId);

    @Query("select coalesce(sum(line.quantity), 0) from SupplierDeliveryLine line where line.delivery.procurement.id = :procurementId")
    BigDecimal receivedByProcurement(@Param("procurementId") Long procurementId);
}
