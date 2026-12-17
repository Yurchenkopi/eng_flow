package ru.yurch.engflow.service;

import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceiptMigrationTest {

    @Test
    void migrationStopsBeforeChangesThenPreservesUnpaidHistoryAndEnforcesBothKeys() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("create table procurements(id bigint primary key,supplier_id bigint,deleted_at timestamp)");
        db.execute("create table procurement_lines(id bigint primary key,procurement_id bigint,requested_quantity numeric)");
        db.execute("create table supplier_invoices(id bigint primary key,supplier_id bigint,payment_submitted_date date,paid_date date)");
        db.execute("create table supplier_invoice_lines(id bigint primary key,procurement_line_id bigint,supplier_invoice_id bigint,"
                + "quantity numeric)");
        db.execute("create table supplier_deliveries(id bigint primary key,procurement_id bigint,created_by_id bigint,received_date date)");
        db.execute("create table supplier_delivery_lines(id bigint primary key,supplier_delivery_id bigint,procurement_line_id bigint,"
                + "quantity numeric(19,4))");
        db.update("insert into procurements values(1,2,null)");
        db.update("insert into procurement_lines values(3,1,10),(4,1,10),(5,1,10)");
        db.update("insert into supplier_invoices values(6,2,current_date,null),(7,2,current_date,null)");
        db.update("insert into supplier_invoice_lines values(8,3,6,3),(9,3,7,3),(10,4,6,1)");
        db.update("insert into supplier_deliveries values(11,1,12,date '2025-01-02')");
        db.update("insert into supplier_delivery_lines values(13,11,3,2.5),(14,11,4,2),(15,11,5,1)");
        String diagnostic = java.nio.file.Files.readString(java.nio.file.Path.of("docs/receipt-diagnostics.sql"));
        assertThat(db.query(diagnostic, (rs, n) -> rs.getString("result"))).containsExactlyInAnyOrder("MISSING", "AMBIGUOUS", "QUANTITY");
        assertThatThrownBy(() -> migrate(ds)).isInstanceOf(liquibase.exception.LiquibaseException.class);
        assertThat(db.queryForObject("select count(*) from information_schema.columns where lower(table_name)='supplier_delivery_lines' "
                + "and lower(column_name)='supplier_invoice_line_id'", Long.class)).isZero();
        db.update("update supplier_invoice_lines set procurement_line_id=5 where id=9");
        db.update("update supplier_invoice_lines set quantity=2 where id=10");
        migrate(ds);
        assertThat(db.queryForObject("""
                select count(*) from supplier_delivery_lines l join supplier_deliveries d on d.id=l.supplier_delivery_id
                join supplier_invoice_lines b on b.id=l.supplier_invoice_line_id join supplier_invoices i on i.id=b.supplier_invoice_id
                where l.id=13 and l.quantity=2.5 and d.created_by_id=12 and d.received_date=date '2025-01-02' and i.paid_date is null
                and b.id=8
                """, Long.class)).isOne();
        for (String invalid : java.util.List.of("null", "9")) {
            assertThatThrownBy(() -> db.update("update supplier_delivery_lines set supplier_invoice_line_id=" + invalid + " where id=13"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
    }

    private void migrate(DriverManagerDataSource ds) throws Exception {
        var migration = new SpringLiquibase();
        migration.setDataSource(ds);
        migration.setChangeLog("classpath:db/changelog/changes/031-invoice-receipts.yaml");
        migration.afterPropertiesSet();
    }
}
