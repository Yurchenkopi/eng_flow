package ru.yurch.engflow.service;

import java.math.BigDecimal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Historical quantities are read, never rewritten. Includes archived and
 * submitted documents.
 */
@Component
class MeasurementUnitUsage {

    private final JdbcClient sql;

    MeasurementUnitUsage(JdbcClient sql) {
        this.sql = sql;
    }

    private static final String QUANTITIES = """
            with items as (
                select id from catalog_items where measurement_unit_id=:unit and (:item=0 or id=:item)
            ), positions as (
                select id from project_items where catalog_item_id in (select id from items)
            ), orders as (
                select id,requested_quantity,rfq_covered from procurement_lines where project_item_id in (select id from positions)
            ), invoices as (
                select id,quantity from supplier_invoice_lines where procurement_line_id in (select id from orders)
            ), allocations as (
                select id,quantity from project_item_allocations where project_item_id in (select id from positions)
            ), transfers as (
                select id,quantity from material_transfer_items where project_item_id in (select id from positions)
            ), requests as (
                select quantity,coverage_start from supplier_request_lines
                where (:item=0 and measurement_unit_id=:unit)
                   or (catalog_id in (select id from items) and (measurement_unit_id is null or measurement_unit_id=:unit))
            ), quantities(qty) as (
                select quantity from allocations union all select requested_quantity from orders
                union all select rfq_covered from orders union all select quantity from invoices
                union all select quantity from supplier_delivery_lines where procurement_line_id in (select id from orders)
                union all select quantity from receipt_deletions where (:item=0 and measurement_unit_id=:unit)
                    or (invoice_line_id in (select id from invoices) and (measurement_unit_id is null or measurement_unit_id=:unit))
                union all select quantity from transfers union all select quantity from material_transfer_invoice_allocations
                    where material_transfer_item_id in (select id from transfers)
                union all select quantity from transfer_act_items where project_item_allocation_id in (select id from allocations)
                union all select quantity from requests union all select coverage_start from requests
            )
            select qty from quantities where mod(qty,cast(:step as numeric(19,4)))<>0 fetch first 1 row only
            """;

    void requireCompatible(long unitId, long itemId, BigDecimal step) {
        if (sql.sql(QUANTITIES).param("unit", unitId).param("item", itemId).param("step", step).query(BigDecimal.class)
                .optional().isPresent()) {
            throw new IllegalArgumentException("Шаг несовместим с сохранёнными количествами. Исторические данные не изменены");
        }
    }

    boolean used(long id, String name) {
        return sql.sql("""
                select exists(select 1 from catalog_items where measurement_unit_id=:id)
                    or exists(select 1 from supplier_request_lines where measurement_unit_id=:id
                        or (measurement_unit_id is null and lower(trim(unit))=lower(trim(:name))))
                    or exists(select 1 from receipt_deletions where measurement_unit_id=:id)
                """).param("id", id).param("name", name).query(Boolean.class).single();
    }
}
