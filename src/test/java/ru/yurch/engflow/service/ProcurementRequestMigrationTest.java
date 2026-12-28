package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;

class ProcurementRequestMigrationTest {

    @Test
    void legacyMarksAreConservativeAndDoNotAttachAnOldLetterToARecreatedLine() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("create table app_users(id bigint primary key)");
        db.execute("create table procurements(id bigint primary key,contract_line_id bigint,rfq_sent_at timestamp,deleted_at timestamp)");
        db.execute("create table project_items(id bigint primary key,catalog_item_id bigint)");
        db.execute("""
                create table procurement_lines(id bigint primary key,procurement_id bigint,project_item_id bigint,
                requested_quantity decimal(19,4),created_at timestamp,updated_at timestamp)
                """);
        db.execute("create table supplier_requests(id bigint primary key,procurement_id bigint,created_at timestamp)");
        db.execute("""
                create table supplier_request_lines(id bigint primary key,request_id bigint,source_item_id bigint,catalog_id bigint,
                contract_line_id bigint,coverage_start decimal(19,4),quantity decimal(19,4))
                """);
        db.execute("""
                create table supplier_request_letters(id bigint primary key,request_id bigint,state varchar(12),smtp_state varchar(12),
                sent_at timestamp,registered_by bigint,registered_name varchar(255),html_body text)
                """);
        db.execute("create view rfq_registered_lines as select id from supplier_request_lines");
        db.execute("create view rfq_purchase_coverage as select id from procurement_lines");
        db.execute("create view rfq_demand_coverage as select id from rfq_purchase_coverage");
        db.update("insert into app_users values(1)");
        db.update("insert into project_items values(1,11),(2,22),(3,33)");
        db.update("insert into procurements values(1,5,'2026-03-01',null)");
        db.update("""
                insert into procurement_lines values
                (100,1,1,4,'2026-01-01','2026-01-01'),(200,1,2,7,'2026-01-01','2026-04-01'),
                (300,1,3,6,'2026-05-01','2026-05-01')
                """);
        db.update("insert into supplier_requests values(8,1,'2026-02-01'),(9,null,'2026-02-01')");
        db.update("insert into supplier_request_lines values(1,8,2,22,5,0,3),(2,8,3,33,5,0,5),(3,9,3,33,5,0,2)");
        db.update("""
                insert into supplier_request_letters values
                (7,8,'SENT','SENT','2026-02-02',1,'Автор','<p>Письмо</p>'),(8,9,'SENT','NONE','2026-02-03',1,'Автор','рынок')
                """);
        var migration = new SpringLiquibase();
        migration.setDataSource(ds);
        migration.setChangeLog("classpath:db/changelog/changes/044-procurement-request-state.yaml");
        migration.afterPropertiesSet();
        assertThat(db.queryForList("select covered from rfq_purchase_coverage order by project_item_id", BigDecimal.class))
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("4"), new BigDecimal("3"), BigDecimal.ZERO);
        assertThat(db.queryForObject("select covered from rfq_demand_coverage where project_item_id=3", BigDecimal.class))
                .isEqualByComparingTo("2");
        assertThat(db.queryForObject("select count(*) from procurement_rfq_events where actor_name is null", Integer.class)).isOne();
        assertThat(db.queryForObject("select html_body from supplier_request_letters where id=7", String.class)).isEqualTo("<p>Письмо</p>");
    }
}
