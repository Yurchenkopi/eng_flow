package ru.yurch.engflow.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class MaintenanceFiles {

    record FileStamp(long size, String hash, Object identity) {
    }

    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
    private static final String LEGACY_EXTENSION = "(?i).+\\.(pdf|jpg|jpeg|png|tif|tiff|xls|xlsx|doc|docx)";
    private static final String FLAT_UUID = "(?i)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\\.[a-z0-9]{1,6}";
    private final Path root;
    private final Path legacy;
    private final JdbcTemplate db;

    MaintenanceFiles(
            @Value("${engflow.storage.root:./data}") String root,
            @Value("${engflow.storage.legacy-invoice-root:./data/invoices}") String legacy,
            JdbcTemplate db) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.legacy = Path.of(legacy).toAbsolutePath().normalize();
        this.db = db;
    }

    Map<Path, FileStamp> plan(MaintenanceCatalog catalog, boolean fingerprint) {
        var result = new LinkedHashMap<Path, FileStamp>();
        addKeys(result, catalog.table("supplier_invoices"), "file_storage_name", "invoice", fingerprint);
        addKeys(result, catalog.table("supplier_requests"), "file_key", "rfq", fingerprint);
        addKeys(result, catalog.table("material_transfers"), "export_storage_key", "transfer", fingerprint);
        return result;
    }

    private void addKeys(Map<Path, FileStamp> result, String table, String column, String kind, boolean fingerprint) {
        for (String key : db.queryForList("select distinct " + column + " from " + table + " where " + column + " is not null",
                String.class)) {
            try {
                Path file = resolve(kind, key);
                if (!result.containsKey(file)) {
                    var stamp = inspect(file, fingerprint);
                    if (stamp != null) {
                        result.put(file, stamp);
                    }
                }
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("Небезопасный путь или недоступный рабочий файл. Проверьте файловое хранилище.");
            }
        }
    }

    Path resolve(String kind, String key) throws IOException {
        if (key == null || key.isBlank() || key.matches("(?s).*[\\x00-\\x1f\\\\:*?\"<>|].*")) {
            throw new IOException("Invalid key");
        }
        String[] parts = key.split("/", -1);
        for (String part : parts) {
            if (part.isBlank() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" ")
                    || part.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?")) {
                throw new IOException("Invalid component");
            }
        }
        boolean pdfInvoice = kind.equals("invoice");
        if (parts.length == 1 && pdfInvoice && key.matches(LEGACY_EXTENSION)) {
            // A bare key historically searched both roots. Never confuse a setting in the
            // flat root with an invoice.
            Path flat = root.resolve(key);
            if (attributes(flat) != null) {
                if (!key.matches(FLAT_UUID)) {
                    throw new IOException("Unclassified flat file");
                }
                return flat;
            }
            if (root.equals(legacy)) {
                throw new IOException("Legacy directory must be dedicated");
            }
            return legacy.resolve(key);
        }
        boolean invoice = pdfInvoice && parts.length == 4 && parts[0].equals("invoices") && parts[1].matches("[0-9]{4}");
        boolean xlsx = key.toLowerCase(Locale.ROOT).endsWith(".xlsx");
        boolean project = parts.length == 4 && parts[0].equals("projects");
        boolean transfer = kind.equals("transfer") && xlsx && project && parts[2].equals("Накладные");
        boolean request = kind.equals("rfq") && xlsx && (project && parts[2].equals("Запросы")
                || parts.length == 3 && parts[0].equals("shared") && parts[1].equals("Запросы"));
        if (!invoice && !transfer && !request) {
            throw new IOException("Unsupported managed key");
        }
        return root.resolve(key);
    }

    private BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    private FileStamp inspect(Path file, boolean fingerprint) throws IOException {
        Path current = file.getRoot();
        for (Path component : file) {
            current = current.resolve(component);
            BasicFileAttributes attr = attributes(current);
            if (attr == null) {
                return null;
            }
            if (attr.isSymbolicLink() || attr.isOther() || BackupPaths.reparse(current) || !current.toRealPath().equals(current)) {
                throw new IOException("Links and reparse points are not allowed");
            }
            if (!file.equals(current) && !attr.isDirectory()) {
                throw new IOException("Expected directory");
            }
            if (file.equals(current)) {
                if (!attr.isRegularFile()) {
                    throw new IOException("Expected regular file");
                }
                return new FileStamp(attr.size(), fingerprint ? hash(file) : "", attr.fileKey());
            }
        }
        throw new IOException("Invalid path");
    }

    private String hash(Path file) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (var stream = new DigestInputStream(Files.newInputStream(file, NOFOLLOW), hash)) {
                stream.transferTo(java.io.OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    int removeVerified(Map<Path, FileStamp> plan) {
        int failed = 0;
        for (var entry : plan.entrySet()) {
            try {
                var current = inspect(entry.getKey(), true);
                if (current != null) {
                    if (!current.equals(entry.getValue())) {
                        failed++;
                    } else {
                        Files.delete(entry.getKey());
                    }
                }
            } catch (IOException | RuntimeException e) {
                failed++;
            }
        }
        return failed;
    }
}
