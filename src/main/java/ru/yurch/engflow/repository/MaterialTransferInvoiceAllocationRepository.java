package ru.yurch.engflow.repository;

import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.yurch.engflow.model.MaterialTransferInvoiceAllocation;

public interface MaterialTransferInvoiceAllocationRepository
        extends
            JpaRepository<MaterialTransferInvoiceAllocation, Long> {

    boolean existsBySupplierInvoiceLineId(Long lineId);

    @Query("select coalesce(sum(allocation.quantity),0) from MaterialTransferInvoiceAllocation allocation "
            + "where allocation.supplierInvoiceLine.id=:lineId")
    BigDecimal allocatedBySupplierInvoiceLineId(@Param("lineId") Long lineId);

    @Query("select coalesce(sum(allocation.quantity),0) from MaterialTransferInvoiceAllocation allocation "
            + "where allocation.supplierInvoiceLine.id=:lineId and "
            + "(:transferId is null or allocation.materialTransferItem.materialTransfer.id<>:transferId)")
    BigDecimal allocatedExcludingTransfer(@Param("lineId") Long lineId, @Param("transferId") Long transferId);
}
