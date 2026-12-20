package ru.yurch.engflow.service;

import java.util.List;
import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractOperationMigrationTest {

    @Test
    void leavesEvenSingleCandidatesUnassignedAndRequiresMatchingProject() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("create table contract_lines(id bigint primary key, project_id bigint not null)");
        db.update("insert into contract_lines values(1,10),(2,20),(3,20)");
        var tables = List.of("procurements", "transfer_acts", "material_transfers", "laser_cutting_orders");
        for (String table : tables) {
            db.execute("create table " + table + "(id bigint primary key, project_id bigint not null, notes varchar(50))");
            db.update("insert into " + table + " values(1,10,'single'),(2,20,'ambiguous'),(3,30,'missing')");
        }
        var migration = new SpringLiquibase();
        migration.setDataSource(ds);
        migration.setChangeLog("classpath:db/changelog/changes/033-contract-operation-links.yaml");
        migration.afterPropertiesSet();
        for (String table : tables) {
            assertThat(db.queryForList("select notes from " + table + " where contract_line_id is null order by id", String.class))
                    .containsExactly("single", "ambiguous", "missing");
            String assign = "update " + table + " set contract_line_id=? where id=1";
            for (long invalid : List.of(2L, 999L)) {
                assertThatThrownBy(() -> db.update(assign, invalid)).isInstanceOf(DataIntegrityViolationException.class);
            }
            assertThat(db.update(assign, 1L)).isOne();
            assertThatThrownBy(() -> db.update("update " + table + " set project_id=20 where id=1"))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThatThrownBy(() -> db.update("delete from contract_lines where id=1")).isInstanceOf(DataIntegrityViolationException.class);
    }
}
