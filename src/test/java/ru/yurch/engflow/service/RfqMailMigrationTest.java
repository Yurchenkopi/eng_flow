package ru.yurch.engflow.service;

import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;

class RfqMailMigrationTest {

    @Test
    void existingManualHistoryAndPreparedContentSurviveMailMigration() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("create table app_users(id bigint primary key)");
        db.execute("create table supplier_request_letters(id bigint primary key,state varchar(12),plain_body text,html_body text)");
        db.execute("create view rfq_registered_lines as select id from supplier_request_letters where state='SENT'");
        db.update(
                """
                        insert into supplier_request_letters values
                        (1,'SENT','История','<p>История</p>'),(2,'READY','Черновик','<p>Черновик</p>')
                        """);
        for (String file : new String[]{"039-mail-accounts", "040-rfq-mail-delivery", "041-rfq-copy-marker"}) {
            var migration = new SpringLiquibase();
            migration.setDataSource(ds);
            migration.setChangeLog("classpath:db/changelog/changes/" + file + ".yaml");
            migration.afterPropertiesSet();
        }
        assertThat(db.queryForList("select state from supplier_request_letters order by id", String.class)).containsExactly("SENT",
                "READY");
        assertThat(db.queryForList("select smtp_state from supplier_request_letters order by id", String.class)).containsExactly("NONE",
                "NONE");
        assertThat(db.queryForList("select plain_body from supplier_request_letters order by id", String.class)).containsExactly("История",
                "Черновик");
        assertThat(db.queryForList("select id from rfq_registered_lines", Long.class)).containsExactly(1L);
        assertThat(db.queryForObject("select count(*) from supplier_request_letters where copy_uid_next is not null", Long.class)).isZero();
    }
}
