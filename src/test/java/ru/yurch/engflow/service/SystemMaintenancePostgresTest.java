package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import ru.yurch.engflow.security.CurrentUserService;

/**
 * Opt-in: starts its OWN temporary cluster; accepts only the client binary
 * directory, never a database URL.
 */
@EnabledIfEnvironmentVariable(named = "ENGFLOW_STAGE611_PG_BIN", matches = ".+")
class SystemMaintenancePostgresTest {

    @TempDir
    Path temp;

    @Test
    void refusesInvalidRequestsAndProtectsAllSystemStateWhileResettingWorkingData() throws Exception {
        Path data = temp.resolve("cluster");
        String role = "fixture_" + UUID.randomUUID().toString().replace("-", "");
        int port;
        try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        run("initdb", "-D", data.toString(), "-A", "trust", "-U", role, "-E", "UTF8", "--locale=C");
        String socketOption = System.getProperty("os.name").startsWith("Windows") ? "" : " -k '" + temp + "'";
        run("pg_ctl", "-D", data.toString(), "-l", temp.resolve("cluster.log").toString(),
                "-o", "-h 127.0.0.1 -p " + port + socketOption, "-w", "start");
        try {
            var ds = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + port + "/postgres", role, "");
            var db = new JdbcTemplate(ds);
            assertThat(Path.of(db.queryForObject("show data_directory", String.class)).toRealPath()).isEqualTo(data.toRealPath());
            var migration = new SpringLiquibase();
            migration.setDataSource(ds);
            migration.setChangeLog("classpath:db/changelog/db.changelog-master.yaml");
            migration.afterPropertiesSet();
            exercise(ds, db);
        } finally {
            SecurityContextHolder.clearContext();
            run("pg_ctl", "-D", data.toString(), "-m", "fast", "-w", "stop");
        }
    }

    private void exercise(DriverManagerDataSource ds, JdbcTemplate db) throws Exception {
        String password = UUID.randomUUID().toString();
        var encoder = new BCryptPasswordEncoder(4);
        String hash = encoder.encode(password);
        db.update("""
                insert into app_users(id,username,password_hash,full_name,created_at,updated_at)
                values (701,'operator',?,'Synthetic fixture',now(),now()),(702,'viewer',?,'Viewer',now(),now())
                """, hash, hash);
        db.update("insert into app_user_roles values(701,'ADMIN'),(702,'USER')");
        db.update(
                "insert into catalog_import_mappings(actor_id,signature,header_row,designation_col,name_col) values(701,'fixture',1,1,2)");
        long originalUnits = db.queryForObject("select count(*) from measurement_units", Long.class);
        long originalTemplates = db.queryForObject("select count(*) from rfq_templates", Long.class);
        var users = new CurrentUserService(db);
        var transport = mock(SystemBackupService.class);
        var ok = new SystemBackupService.Entry("fixture-only.zip", Instant.now(), 1, "SUCCESS");
        var gate = new MaintenanceGate();
        Path store = Files.createDirectory(temp.resolve("documents"));
        var files = new MaintenanceFiles(store.toString(), store.resolve("old").toString(), db);
        var service = new SystemMaintenanceService(db, users, encoder, gate, transport, files, new DataSourceTransactionManager(ds));
        // Work references real system rows; document metadata follows the application's
        // original storage contract.
        db.update("""
                insert into organizations(id,name) values(400,'Fixture')
                """);
        String key = "invoices/2026/Fixture/fixture.pdf";
        db.update("""
                insert into supplier_invoices(supplier_id,invoice_number,invoice_date,file_storage_name,currency_code,created_at,updated_at)
                values(400,'1',current_date,?,'RUB',now(),now())
                """, key);
        var doc = store.resolve(key);
        Files.createDirectories(doc.getParent());
        Files.writeString(doc, "synthetic");
        var keep = doc.resolveSibling("unreferenced.txt");
        Files.writeString(keep, "private fixture");
        login("operator");
        var preview = service.preview();
        login("viewer");
        assertThatThrownBy(service::preview).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.clean(password, "УДАЛИТЬ", preview)).isInstanceOf(AccessDeniedException.class);
        login("operator");
        assertThatThrownBy(() -> service.clean("bad", "УДАЛИТЬ", preview)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.clean(password, " УДАЛИТЬ", preview)).isInstanceOf(IllegalArgumentException.class);
        assertThat(preview).contains(new SystemMaintenanceService.CountRow("managed_files", "Доступные рабочие файлы без дубликатов", 1));
        when(transport.create()).thenReturn(new SystemBackupService.Entry("failure", Instant.now(), 0, "FAILED"));
        assertThatThrownBy(() -> service.clean(password, "УДАЛИТЬ", preview)).isInstanceOf(IllegalStateException.class);
        assertThat(doc).exists();
        assertThat(db.queryForObject("select count(*) from supplier_invoices", Long.class)).isOne();
        when(transport.create()).thenReturn(ok);
        db.execute("create table future_work(id int primary key)");
        assertThatThrownBy(() -> service.clean(password, "УДАЛИТЬ", preview)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(service::preview).isInstanceOf(IllegalStateException.class);
        db.execute("drop table future_work");
        var stale = new ArrayList<>(preview);
        stale.removeLast();
        assertThatThrownBy(() -> service.clean(password, "УДАЛИТЬ", stale)).isInstanceOf(IllegalStateException.class);
        assertThat(service.clean(password, "УДАЛИТЬ", preview).status()).isEqualTo("SUCCESS");
        assertThat(gate.generation()).isOne();
        assertThat(service.preview()).allMatch(row -> row.count() == 0);
        assertThat(doc).doesNotExist();
        assertThat(keep).hasContent("private fixture");
        assertThat(db.queryForObject("select password_hash from app_users where id=701", String.class)).isEqualTo(hash);
        assertThat(db.queryForObject("select count(*) from catalog_import_mappings where actor_id=701", Long.class)).isOne();
        assertThat(db.queryForObject("select count(*) from measurement_units", Long.class)).isEqualTo(originalUnits);
        assertThat(db.queryForObject("select count(*) from rfq_templates", Long.class)).isEqualTo(originalTemplates);
        assertThat(service.clean(password, "УДАЛИТЬ", service.preview()).status()).isEqualTo("SUCCESS");
        assertThat(service.history()).filteredOn(x -> x.status().equals("SUCCESS")).hasSize(2);
        // Current UI calls the RFQ primary key its number.
        assertThat(db.queryForObject("select nextval(pg_get_serial_sequence('supplier_requests','id'))", Long.class)).isOne();
    }

    private void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, "", List.of()));
    }

    private void run(String name, String... args) throws Exception {
        var bin = Path.of(System.getenv("ENGFLOW_STAGE611_PG_BIN")).toAbsolutePath();
        String suffix = System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
        List<String> command = new ArrayList<>(List.of(bin.resolve(name + suffix).toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(temp.resolve("tool.log").toFile()).start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Temporary PostgreSQL process did not finish");
        }
        assertThat(process.exitValue())
                .as(name + " failed: " + new String(Files.readAllBytes(temp.resolve("tool.log")), java.nio.charset.StandardCharsets.UTF_8))
                .isZero();
    }
}
