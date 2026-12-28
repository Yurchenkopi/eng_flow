package ru.yurch.engflow.service;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;

@Service
public class SystemMaintenanceService {

    public record CountRow(String tableName, String label, long count) {
    }

    public record Operation(long id, LocalDateTime startedAt, String actor, String status, String backupName, String message) {
    }

    private static final String COLUMNS = "id,started_at,actor,status,backup_name,message";
    private static final String JOURNAL = "system_maintenance_operations";
    private static final RowMapper<Operation> OPERATION = (rs, row) -> new Operation(rs.getLong(1),
            rs.getTimestamp(2).toLocalDateTime(), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6));

    private static final class Run {

        private String backup;
        private boolean commitRequested;
        private String phase = "проверка схемы и блокировка таблиц";
    }

    private final JdbcTemplate db;
    private final CurrentUserService users;
    private final PasswordEncoder passwords;
    private final MaintenanceGate gate;
    private final SystemBackupService backup;
    private final MaintenanceFiles files;
    private final TransactionTemplate tx;
    private final TransactionTemplate previewTx;

    public SystemMaintenanceService(
            JdbcTemplate db,
            CurrentUserService users,
            PasswordEncoder passwords,
            MaintenanceGate gate,
            SystemBackupService backup,
            MaintenanceFiles files,
            PlatformTransactionManager manager) {
        this.db = db;
        this.users = users;
        this.passwords = passwords;
        this.gate = gate;
        this.backup = backup;
        this.files = files;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        previewTx = new TransactionTemplate(manager);
        previewTx.setReadOnly(true);
        previewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        previewTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public List<CountRow> preview() {
        admin();
        return previewTx.execute(status -> {
            var catalog = new MaintenanceCatalog(db);
            catalog.verifyVisibleSchema();
            var counts = new ArrayList<>(catalog.counts());
            counts.add(new CountRow("managed_files", "Доступные рабочие файлы без дубликатов", files.plan(catalog, false).size()));
            return List.copyOf(counts);
        });
    }

    public List<Operation> history() {
        admin();
        return db.query("select " + COLUMNS + " from " + JOURNAL + " order by id desc", OPERATION);
    }

    public Operation clean(String password, String confirmation, List<CountRow> expected) {
        if (expected == null || expected.isEmpty()) {
            throw new IllegalArgumentException("Для подтверждения откройте предварительный просмотр.");
        }
        return confirmed(password, confirmation, List.copyOf(expected));
    }

    private Operation confirmed(String password, String confirmation, List<CountRow> expected) {
        var actor = admin();
        if (!"УДАЛИТЬ".equals(confirmation)) {
            throw new IllegalArgumentException("Для подтверждения введите УДАЛИТЬ без пробелов.");
        }
        checkPassword(actor, password);
        return gate.exclusive(() -> execute(actor, password, expected));
    }

    private CurrentUserService.Actor admin() {
        var session = users.require();
        var fresh = users.byUsername(session.username());
        if (fresh == null || fresh.id() != session.id() || fresh.version() != session.version() || !fresh.has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Требуются права действующего администратора.");
        }
        return fresh;
    }

    private void checkPassword(CurrentUserService.Actor actor, String password) {
        if (password == null || password.isEmpty() || password.length() > 1024) {
            throw new IllegalArgumentException("Неверный текущий пароль.");
        }
        var hash = db.queryForList("""
                select u.password_hash from app_users u join app_user_roles r on r.app_user_id=u.id and r.role='ADMIN'
                where u.id=? and u.enabled=true and u.security_version=?
                """, String.class, actor.id(), actor.version());
        if (hash.size() != 1 || !passwords.matches(password, hash.getFirst())) {
            throw new IllegalArgumentException("Неверный текущий пароль.");
        }
    }

    private Operation execute(CurrentUserService.Actor actor, String password, List<CountRow> expected) {
        var run = new Run();
        long id = Objects.requireNonNull(tx.execute(s -> db.queryForObject("insert into " + JOURNAL
                + " (actor,status,message) values (?,'RUNNING',?) returning id", Long.class,
                actor.username(), "Проверка резервной копии и условий очистки.")));
        Map<Path, MaintenanceFiles.FileStamp> manifest;
        try {
            manifest = Objects.requireNonNull(tx.execute(s -> clearDatabase(actor, password, id, run, expected)));
        } catch (RuntimeException ex) {
            // Never store exception text: JDBC/OS errors may contain private paths or
            // connection details.
            String message = "Очистка не выполнена: " + run.phase + ". Рабочие файлы не удалялись.";
            if (run.commitRequested) {
                gate.invalidateWorkSessions();
            }
            // Connection loss after COMMIT can hide a successful commit. Never overwrite
            // its durable PENDING marker.
            Operation observed;
            try {
                observed = tx.execute(s -> {
                    db.update("update " + JOURNAL + " set status='FAILED',backup_name=?,message=? where id=? and status='RUNNING'",
                            run.backup, message, id);
                    return db.queryForObject("select " + COLUMNS + " from " + JOURNAL + " where id=?", OPERATION, id);
                });
            } catch (RuntimeException unavailable) {
                throw new IllegalStateException("Не удалось подтвердить результат в журнале. Проверьте его после восстановления связи.");
            }
            if (observed != null && !"FAILED".equals(observed.status())) {
                return observed;
            }
            if (ex instanceof AccessDeniedException denied) {
                throw denied;
            }
            throw new IllegalStateException(message);
        }
        // REQUIRES_NEW is committed, not merely flushed. Old forms/import previews may
        // refer to recycled work IDs.
        gate.invalidateWorkSessions();
        int remaining = files.removeVerified(manifest);
        if (remaining > 0) {
            return update(id, "PARTIAL", run.backup, "База очищена; не удалось удалить файлов: " + remaining
                    + ". Резервная копия сохранена. Проверьте раздел восстановления в инструкции.");
        }
        return update(id, "SUCCESS", run.backup, "Рабочие данные очищены. Обработано файлов: " + manifest.size()
                + ". Пользователи, настройки и резервные копии сохранены.");
    }

    private Map<Path, MaintenanceFiles.FileStamp> clearDatabase(
            CurrentUserService.Actor actor,
            String password,
            long id,
            Run run,
            List<CountRow> expected) {
        var catalog = new MaintenanceCatalog(db);
        catalog.lockAndValidate();
        var fresh = admin();
        if (fresh.id() != actor.id() || fresh.version() != actor.version()) {
            throw new AccessDeniedException("Повторите вход под своей учётной записью.");
        }
        checkPassword(fresh, password);
        run.phase = "проверка рабочих документов";
        var manifest = files.plan(catalog, true);
        var counts = new ArrayList<>(catalog.counts());
        counts.add(new CountRow("managed_files", "Доступные рабочие файлы без дубликатов", manifest.size()));
        if (!counts.equals(expected)) {
            run.phase = "количество объектов изменилось; откройте предварительный просмотр повторно";
            throw new IllegalArgumentException("Количество объектов изменилось.");
        }
        run.phase = "создание и проверка полной резервной копии";
        var archive = backup.create();
        if (archive == null || !"SUCCESS".equals(archive.status()) || archive.name() == null || archive.name().isBlank()
                || archive.sizeBytes() <= 0) {
            throw new IllegalStateException("Нет проверенной резервной копии.");
        }
        run.backup = archive.name();
        run.phase = "очистка таблиц и контроль системных данных";
        var baseline = catalog.systemSnapshot();
        catalog.emptyWorkTables();
        if (!baseline.equals(catalog.systemSnapshot())) {
            throw new IllegalStateException("Не пройдена проверка сохранности системных данных.");
        }
        db.update("update " + JOURNAL + " set status='PENDING',backup_name=?,message=? where id=?", run.backup,
                "Таблицы очищены. Завершение обработки файлов ещё не подтверждено.", id);
        run.commitRequested = true;
        return manifest;
    }

    private Operation update(long id, String state, String archive, String message) {
        return tx.execute(s -> db.queryForObject("update " + JOURNAL + " set status=?,backup_name=?,message=? where id=? returning "
                + COLUMNS, OPERATION, state, archive, message, id));
    }
}
