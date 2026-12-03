package ru.yurch.engflow.service;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileStorageService {

    private final Path storageRoot;
    private final Path legacyInvoiceRoot;

    public FileStorageService(
            @Value("${engflow.storage.root:./data}") String root,
            @Value("${engflow.storage.legacy-invoice-root:./data/invoices}") String legacyInvoiceRoot) {
        storageRoot = Path.of(root).toAbsolutePath().normalize();
        this.legacyInvoiceRoot = Path.of(legacyInvoiceRoot).toAbsolutePath().normalize();
    }

    public StoredFile store(
            MultipartFile source,
            String category,
            List<String> directories,
            String logicalBaseName) {
        return store(source, category, directories, logicalBaseName, null);
    }

    public StoredFile replace(
            MultipartFile source,
            String category,
            List<String> directories,
            String logicalBaseName,
            String currentStorageKey) {
        return store(source, category, directories, logicalBaseName, currentStorageKey);
    }

    public StoredFile storeGenerated(
            byte[] content,
            String originalFileName,
            String contentType,
            String category,
            List<String> directories,
            String logicalBaseName) {
        return storeGenerated(content, originalFileName, contentType, category, directories, logicalBaseName, null);
    }

    public StoredFile replaceGenerated(
            byte[] content,
            String originalFileName,
            String contentType,
            String category,
            List<String> directories,
            String logicalBaseName,
            String currentStorageKey) {
        return storeGenerated(content, originalFileName, contentType, category, directories, logicalBaseName, currentStorageKey);
    }

    private StoredFile storeGenerated(
            byte[] content,
            String originalFileName,
            String contentType,
            String category,
            List<String> directories,
            String logicalBaseName,
            String currentStorageKey) {
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("Файл пуст");
        }
        String fileExtension = extension(originalFileName);
        String displayBase = sanitizeComponent(logicalBaseName);
        Path relativeDirectory = Path.of(sanitizeComponent(category));
        for (String directory : directories) {
            relativeDirectory = relativeDirectory.resolve(sanitizeComponent(directory));
        }
        Path directory = resolve(relativeDirectory);
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, ".generated-", ".tmp");
            try (var input = new ByteArrayInputStream(content)) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            Path target = moveToAvailableTarget(temporary, relativeDirectory, displayBase, fileExtension, currentStorageKey);
            return new StoredFile(toStorageKey(target), target.getFileName().toString(), contentType);
        } catch (IOException exception) {
            deleteTemporary(temporary);
            throw new IllegalStateException("Не удалось сохранить сформированный файл", exception);
        }
    }

    private StoredFile store(
            MultipartFile source,
            String category,
            List<String> directories,
            String logicalBaseName,
            String currentStorageKey) {
        if (source == null || source.isEmpty()) {
            throw new IllegalArgumentException("Выберите файл");
        }
        String extension = extension(Optional.ofNullable(source.getOriginalFilename()).orElse(""));
        String displayBase = sanitizeComponent(logicalBaseName);
        Path relativeDirectory = Path.of(sanitizeComponent(category));
        for (String directory : directories) {
            relativeDirectory = relativeDirectory.resolve(sanitizeComponent(directory));
        }
        Path directory = resolve(relativeDirectory);
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, ".upload-", ".tmp");
            try (var input = source.getInputStream()) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            Path target = moveToAvailableTarget(
                    temporary, relativeDirectory, displayBase, extension, currentStorageKey);
            return new StoredFile(toStorageKey(target), target.getFileName().toString(), source.getContentType());
        } catch (IOException exception) {
            deleteTemporary(temporary);
            throw new IllegalStateException("Не удалось сохранить файл в хранилище", exception);
        }
    }

    private Path moveToAvailableTarget(
            Path temporary,
            Path relativeDirectory,
            String base,
            String extension,
            String currentStorageKey)
            throws IOException {
        int suffix = 0;
        while (true) {
            Path target = resolve(relativeDirectory.resolve(fileName(base, extension, suffix)));
            if (isCurrentManagedFile(target, currentStorageKey)) {
                return replaceExisting(temporary, target);
            }
            if (Files.exists(target)) {
                suffix++;
                continue;
            }
            try {
                return Files.move(temporary, target);
            } catch (FileAlreadyExistsException exception) {
                suffix++;
            }
        }
    }

    private Path replaceExisting(Path temporary, Path target) throws IOException {
        try {
            return Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            return Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private boolean isCurrentManagedFile(Path preferredTarget, String currentStorageKey) {
        if (currentStorageKey == null || currentStorageKey.isBlank()) {
            return false;
        }
        Path relative = keyPath(currentStorageKey);
        return relative.getNameCount() > 1 && resolve(relative).equals(preferredTarget) && Files.exists(preferredTarget);
    }

    private String fileName(String base, String extension, int suffix) {
        String suffixPart = suffix == 0 ? "" : "_" + suffix;
        return base + suffixPart + (extension.isEmpty() ? "" : "." + extension);
    }

    public Resource resource(String storageKey) {
        return new FileSystemResource(resolveExisting(storageKey));
    }

    public boolean exists(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return false;
        }
        return Files.isRegularFile(resolveExisting(storageKey));
    }

    public void delete(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolveExisting(storageKey));
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось удалить managed file", exception);
        }
    }

    Path resolveStorageKey(String storageKey) {
        return resolve(keyPath(storageKey));
    }

    private Path resolveExisting(String storageKey) {
        Path relative = keyPath(storageKey);
        Path managed = resolve(relative);
        if (Files.exists(managed) || relative.getNameCount() != 1) {
            return managed;
        }
        Path legacy = legacyInvoiceRoot.resolve(relative).normalize();
        if (!legacy.startsWith(legacyInvoiceRoot)) {
            throw new IllegalArgumentException("Storage key выходит за пределы хранилища");
        }
        return legacy;
    }

    private Path keyPath(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new IllegalArgumentException("Storage key не задан");
        }
        if (storageKey.contains("\\")) {
            throw new IllegalArgumentException("Некорректный storage key");
        }
        Path path = Path.of(storageKey);
        if (path.isAbsolute() || path.normalize().startsWith("..")) {
            throw new IllegalArgumentException("Storage key выходит за пределы хранилища");
        }
        return path.normalize();
    }

    private Path resolve(Path relative) {
        Path resolved = storageRoot.resolve(relative).normalize();
        if (!resolved.startsWith(storageRoot)) {
            throw new IllegalArgumentException("Путь выходит за пределы хранилища");
        }
        return resolved;
    }

    private String toStorageKey(Path path) {
        return storageRoot.relativize(path).toString().replace(java.io.File.separatorChar, '/');
    }

    private String sanitizeComponent(String value) {
        String source = value == null ? "" : value.trim();
        String safe = source.replaceAll("[\\x00-\\x1f/\\\\:*?\"<>|]+", "_")
                .replaceAll("\\.{2,}", "_")
                .replaceAll("\\s+", " ")
                .replaceAll("[ .]+$", "")
                .trim();
        if (safe.isBlank() || safe.equals(".") || safe.equals("..")) {
            return "document";
        }
        return safe.length() > 120 ? safe.substring(0, 120) : safe;
    }

    private String extension(String name) {
        String leaf = name.replace('\\', '/');
        leaf = leaf.substring(leaf.lastIndexOf('/') + 1);
        int dot = leaf.lastIndexOf('.');
        if (dot < 0 || dot == leaf.length() - 1) {
            return "";
        }
        return leaf.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private void deleteTemporary(Path temporary) {
        if (temporary == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException ignored) {
            // The failed upload is already reported; a temporary orphan can be cleaned
            // administratively.
        }
    }
}
