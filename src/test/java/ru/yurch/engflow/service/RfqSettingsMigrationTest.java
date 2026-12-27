package ru.yurch.engflow.service;

import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RfqSettingsMigrationTest {

    @Test
    void migratesExistingSignaturesAndRetainsHistoricalDocumentMode() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("create table app_users(id bigint primary key,rfq_signature text)");
        db.execute("create table rfq_templates(id bigint primary key,name varchar(150))");
        db.execute("create table supplier_requests(id bigint primary key,signature text)");
        db.execute("create table supplier_request_letters(id bigint primary key,plain_body text,html_body text)");
        db.update("insert into app_users values(1,?),(2,?),(3,null),(4,'')", "Автор\nСтрока 2", "Другой");
        db.update("insert into rfq_templates values(1,'HTML'),(2,'XLSX')");
        db.update("insert into supplier_requests values(1,'Старая подпись')");
        db.update("insert into supplier_request_letters values(1,'Неизменяемый текст','<table><tr><td>4</td></tr></table>')");
        var migration = new SpringLiquibase();
        migration.setDataSource(ds);
        migration.setChangeLog("classpath:db/changelog/changes/038-rfq-settings.yaml");
        migration.afterPropertiesSet();

        assertThat(db.queryForList("select body from rfq_signatures order by user_id", String.class))
                .containsExactly("Автор\nСтрока 2", "Другой");
        assertThat(db.queryForList("select name from rfq_signatures order by user_id", String.class))
                .containsExactly("Основная", "Основная");
        assertThat(db.queryForList("select default_for_user from rfq_signatures order by user_id", Long.class)).containsExactly(1L, 2L);
        assertThat(db.queryForObject("select count(*) from rfq_templates where not archived", Long.class)).isEqualTo(2);
        assertThat(db.queryForObject("select numbered from supplier_requests where id=1", Boolean.class)).isFalse();
        assertThat(db.queryForObject("select signature from supplier_requests where id=1", String.class)).isEqualTo("Старая подпись");
        assertThat(db.queryForObject("select plain_body from supplier_request_letters where id=1", String.class))
                .isEqualTo("Неизменяемый текст");
        assertThat(db.queryForObject("select html_body from supplier_request_letters where id=1", String.class))
                .isEqualTo("<table><tr><td>4</td></tr></table>");
        assertThatThrownBy(() -> db.update("insert into rfq_signatures(user_id,name,body,default_for_user) values(1,'Ещё','Текст',1)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> db.update("insert into rfq_signatures(user_id,name,body,default_for_user) values(3,'Чужая','Текст',4)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        db.update("insert into rfq_signatures(user_id,name,body) values(1,'Краткая','Текст'),(2,'Краткая','Текст')");
        assertThat(db.queryForObject("select count(*) from rfq_signatures", Long.class)).isEqualTo(4);
    }
}
