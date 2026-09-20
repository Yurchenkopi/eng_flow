package ru.yurch.engflow.service;

import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierInvoiceMigrationTest {

    @Test
    void existingInvoiceKeepsDataAndReceivesSupplierFromProcurement() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:invoice_migration_" + UUID.randomUUID()
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE organizations (id BIGINT PRIMARY KEY)");
        jdbc.execute("CREATE TABLE procurements (id BIGINT PRIMARY KEY, supplier_id BIGINT NOT NULL)");
        jdbc.execute("CREATE TABLE supplier_invoices (id BIGINT PRIMARY KEY, procurement_id BIGINT NOT NULL, "
                + "invoice_number VARCHAR(255), file_original_name VARCHAR(255), file_storage_name VARCHAR(255))");
        jdbc.execute("ALTER TABLE supplier_invoices ADD CONSTRAINT fk_supplier_invoices_procurement "
                + "FOREIGN KEY (procurement_id) REFERENCES procurements(id)");
        jdbc.execute("CREATE INDEX idx_supplier_invoices_procurement_id ON supplier_invoices(procurement_id)");
        jdbc.update("INSERT INTO organizations(id) VALUES (10)");
        jdbc.update("INSERT INTO procurements(id, supplier_id) VALUES (20, 10)");
        jdbc.update("INSERT INTO supplier_invoices"
                + "(id, procurement_id, invoice_number, file_original_name, file_storage_name) "
                + "VALUES (30, 20, 'СЧ-30', 'old.pdf', 'legacy-file-key')");

        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:db/changelog/changes/025-decouple-supplier-invoices-from-procurement.yaml");
        liquibase.afterPropertiesSet();

        assertThat(jdbc.queryForObject("SELECT supplier_id FROM supplier_invoices WHERE id=30", Long.class)).isEqualTo(10L);
        assertThat(jdbc.queryForObject("SELECT invoice_number FROM supplier_invoices WHERE id=30", String.class))
                .isEqualTo("СЧ-30");
        assertThat(jdbc.queryForObject("SELECT file_original_name FROM supplier_invoices WHERE id=30", String.class))
                .isEqualTo("old.pdf");
        assertThat(jdbc.queryForObject("SELECT file_storage_name FROM supplier_invoices WHERE id=30", String.class))
                .isEqualTo("legacy-file-key");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE table_name='supplier_invoices' AND column_name='procurement_id'", Integer.class)).isZero();
    }
}
