package ru.yurch.engflow.service;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.yurch.engflow.mail.MailRecoverySettings;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;

@Service
public class SystemBackupService {

    public record Entry(String name, Instant createdAt, long sizeBytes, String status) {
    }

    private static final Pattern NAME = Pattern.compile("engflow-([0-9]{13})-[a-f0-9-]{36}\\.(zip|failed)");
    private static final String GENERIC_ERROR = "Копия не создана. Проверьте доступ к PostgreSQL, файлам и свободное место.";
    private static final String REFERENCED_FILES = """
            select file_storage_name from supplier_invoices where file_storage_name is not null
            union select export_storage_key from material_transfers where export_storage_key is not null
            union select file_key from supplier_requests where file_key is not null
            """;
    private final Environment environment;
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final CurrentUserService users;
    private final MailRecoverySettings mail;
    private final MaintenanceGate gate;

    public SystemBackupService(
            Environment environment,
            JdbcTemplate db,
            PlatformTransactionManager transactions,
            CurrentUserService users,
            MailRecoverySettings mail,
            MaintenanceGate gate) {
        this.environment = environment;
        this.db = db;
        this.transaction = new TransactionTemplate(transactions);
        this.users = users;
        this.mail = mail;
        this.gate = gate;
    }

    public String configurationStatus() {
        requireAdmin(false);
        try {
            repository();
            dbTarget();
            BackupPostgres.tool(bin(), "pg_dump");
            BackupPostgres.tool(bin(), "pg_restore");
            return "Готово к резервному копированию";
        } catch (BackupProblem ex) {
            return ex.getMessage();
        } catch (RuntimeException | IOException ex) {
            return "Проверьте конфигурацию и права доступа к каталогу копий.";
        }
    }

    public List<Entry> list() {
        requireAdmin(false);
        var entries = new ArrayList<Entry>();
        try (var files = Files.newDirectoryStream(repository(), "engflow-*")) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                var match = NAME.matcher(name);
                if (match.matches() && Files.isRegularFile(file, BackupPaths.NO_LINK)) {
                    boolean success = "zip".equals(match.group(2));
                    entries.add(new Entry(name, Instant.ofEpochMilli(Long.parseLong(match.group(1))),
                            success ? Files.size(file) : 0, success ? "SUCCESS" : "FAILED"));
                }
            }
        } catch (IOException | RuntimeException ex) {
            return List.of();
        }
        entries.sort(Comparator.comparing(Entry::createdAt).reversed());
        return List.copyOf(entries);
    }

    public Entry create() {
        gate.assertExclusive();
        requireAdmin(true);
        Path root;
        try {
            root = repository();
        } catch (BackupProblem ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BackupProblem("Резервная копия недоступна: проверьте настройки каталога и его права.");
        }
        Instant start = Instant.ofEpochMilli(System.currentTimeMillis());
        String id = "engflow-" + start.toEpochMilli() + "-" + UUID.randomUUID();
        try {
            return transaction.execute(status -> {
                lockApplicationTables();
                try {
                    return assemble(root, id, start);
                } catch (IOException ex) {
                    throw new BackupProblem(GENERIC_ERROR);
                }
            });
        } catch (RuntimeException ex) {
            try {
                if (!Files.exists(root.resolve(id + ".zip"), BackupPaths.NO_LINK)) {
                    Files.createFile(root.resolve(id + ".failed"));
                }
            } catch (IOException ignored) {
                // Out of disk/access: cannot record failure; never report success.
            }
            throw ex instanceof BackupProblem problem ? problem : new BackupProblem(GENERIC_ERROR);
        }
    }

    private void lockApplicationTables() {
        BackupPostgres.Target configured = dbTarget();
        String user = environment.getProperty("spring.datasource.username", "");
        Boolean matches = db
                .execute((ConnectionCallback<Boolean>) conn -> configured.equals(BackupPostgres.target(conn.getMetaData().getURL()))
                        && user.equals(conn.getMetaData().getUserName()) && "public".equals(conn.getSchema()));
        if (!Boolean.TRUE.equals(matches)) {
            throw new BackupProblem("Активное подключение приложения не совпадает с настройками резервирования PostgreSQL.");
        }
        List<String> names = db.queryForList("""
                select quote_ident(n.nspname) || '.' || quote_ident(c.relname) from pg_catalog.pg_class c
                join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                where n.nspname='public' and c.relkind in ('r','p') order by c.relname
                """, String.class);
        if (names.isEmpty()) {
            throw new BackupProblem("В базе не найдены таблицы EngFlow.");
        }
        // Identifiers come exclusively from PostgreSQL quote_ident(), never from an
        // HTTP parameter.
        db.execute("LOCK TABLE " + String.join(",", names) + " IN SHARE MODE NOWAIT");
    }

    private Entry assemble(Path root, String id, Instant start) throws IOException {
        Path stage = Files.createTempDirectory(root, ".pending-");
        Path dump = stage.resolve("database.dump");
        Path zip = stage.resolve("backup.zip");
        Path storage = storage();
        Path legacy = legacy();
        try {
            BackupPaths.privateDirectory(stage);
            if (!BackupPaths.directory(storage) || !legacy.startsWith(storage) && !BackupPaths.directory(legacy)) {
                throw new BackupProblem("Хранилище документов или отдельный каталог прежних счетов не существует.");
            }
            Properties config = recoveryConfig(start, storage, legacy);
            BackupPostgres.dump(dump, bin(), dbTarget(), environment.getProperty("spring.datasource.username", ""),
                    environment.getProperty("spring.datasource.password", ""));
            Map<String, String> expected;
            try (var archive = new BackupArchive(zip)) {
                archive.writeFile("database.dump", dump);
                archive.storage(storage, "storage");
                if (!legacy.startsWith(storage)) {
                    archive.storage(legacy, "legacy-invoices");
                }
                checkReferences(archive, config.getProperty("recovery.legacy-invoices"));
                archive.config(config);
                expected = archive.manifest();
            }
            BackupArchive.verify(zip, expected);
            try (var channel = FileChannel.open(zip, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            long bytes = Files.size(zip);
            String name = id + ".zip";
            Files.move(zip, root.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            return new Entry(name, start, bytes, "SUCCESS");
        } finally {
            // Fixed private staging names, never recursively delete a path supplied by a
            // request.
            discard(zip);
            discard(dump);
            discard(stage);
        }
    }

    private static void discard(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A private .pending-* can be removed offline. It is never shown as a completed
            // backup.
        }
    }

    private Properties recoveryConfig(Instant start, Path storage, Path legacy) {
        Properties p;
        try {
            boolean encrypted = Boolean.TRUE.equals(db.queryForObject("select exists(select 1 from mail_accounts)", Boolean.class));
            p = mail.snapshot(encrypted);
        } catch (IllegalStateException ex) {
            throw new BackupProblem("Проверьте ключ шифрования почты и его отдельную защищённую резервную копию.");
        }
        p.setProperty("mail.key.recovery", "Restore matching ENGFLOW_MAIL_ENCRYPTION_KEY from separate escrow; see docs/system-backup.md");
        p.setProperty("archive.format", "1");
        p.setProperty("archive.created.utc", start.toString());
        p.setProperty("engflow.stage", "6.1.1");
        String version = SystemBackupService.class.getPackage().getImplementationVersion();
        p.setProperty("engflow.build", version == null ? "source-checkout" : version);
        p.setProperty("schema.latest-changeset", db.queryForObject(
                "select id from databasechangelog order by orderexecuted desc limit 1", String.class));
        p.setProperty("postgres.version", db.queryForObject("show server_version", String.class));
        p.setProperty("postgres.database", dbTarget().database());
        p.setProperty("postgres.encoding", db.queryForObject("show server_encoding", String.class));
        String collate = db.queryForObject("select datcollate from pg_database where datname=current_database()", String.class);
        p.setProperty("postgres.collate", collate);
        String ctype = db.queryForObject("select datctype from pg_database where datname=current_database()", String.class);
        p.setProperty("postgres.ctype", ctype);
        p.setProperty("postgres.owner", db.queryForObject("select current_user", String.class));
        p.setProperty("engflow.storage.root", storage.toString());
        p.setProperty("engflow.storage.legacy-invoice-root", legacy.toString());
        String legacyEntry = legacy.startsWith(storage) ? storageEntry(storage.relativize(legacy)) : "legacy-invoices";
        p.setProperty("recovery.legacy-invoices", legacyEntry);
        p.setProperty("server.port", environment.getProperty("server.port", "8080"));
        p.setProperty("server.servlet.session.cookie.secure", environment.getProperty("server.servlet.session.cookie.secure", "false"));
        return p;
    }

    private static String storageEntry(Path relative) {
        String suffix = relative.toString().replace(java.io.File.separatorChar, '/');
        return suffix.isBlank() ? "storage" : "storage/" + suffix;
    }

    private void checkReferences(BackupArchive archive, String legacyPrefix) {
        for (String key : db.queryForList(REFERENCED_FILES, String.class)) {
            if (key.isBlank() || key.contains("\\") || key.startsWith("/") || key.chars().anyMatch(Character::isISOControl)
                    || !key.equals(Path.of(key).normalize().toString().replace(java.io.File.separatorChar, '/'))
                    || !archive.hasFile("storage/" + key) && (key.contains("/") || !archive.hasFile(legacyPrefix + "/" + key))) {
                throw new BackupProblem("В БД есть ссылка на отсутствующий или недоступный документ. Проверьте хранилища.");
            }
        }
    }

    private Path repository() throws IOException {
        String setting = environment.getProperty("engflow.backup.root", environment.getProperty("ENGFLOW_BACKUP_ROOT", ""));
        return BackupPaths.repository(setting, storage(), legacy());
    }

    private Path storage() {
        return Path.of(environment.getProperty("engflow.storage.root", "./data")).toAbsolutePath().normalize();
    }

    private Path legacy() {
        return Path.of(environment.getProperty("engflow.storage.legacy-invoice-root", "./data/invoices")).toAbsolutePath().normalize();
    }

    private String bin() {
        return environment.getProperty("engflow.backup.postgres-bin", environment.getProperty("ENGFLOW_POSTGRES_BIN", ""));
    }

    private BackupPostgres.Target dbTarget() {
        return BackupPostgres.target(environment.getProperty("spring.datasource.url"));
    }

    private void requireAdmin(boolean fresh) {
        var actor = users.require();
        if (fresh) {
            actor = users.byUsername(actor.username());
        }
        if (actor == null || !actor.has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Резервные копии доступны только администратору.");
        }
    }
}
