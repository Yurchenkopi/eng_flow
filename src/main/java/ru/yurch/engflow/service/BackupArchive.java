package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class BackupArchive implements AutoCloseable {

    private final ZipOutputStream output;
    private final Map<String, String> hashes = new TreeMap<>();

    BackupArchive(Path target) throws IOException {
        output = new ZipOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW));
        output.setLevel(java.util.zip.Deflater.BEST_SPEED);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new BackupProblem("Нет поддержки SHA-256.");
        }
    }

    void storage(Path root, String prefix) throws IOException {
        if (!BackupPaths.directory(root)) {
            folder(prefix);
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                checkPath(dir, attrs);
                String relative = root.relativize(dir).toString().replace(java.io.File.separatorChar, '/');
                folder(relative.isEmpty() ? prefix : prefix + "/" + relative);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                checkPath(file, attrs);
                if (!attrs.isRegularFile()) {
                    throw new IOException("not a regular storage file");
                }
                String relative = root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                writeFile(prefix + "/" + relative, file);
                BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, BackupPaths.NO_LINK);
                if (!after.isRegularFile() || !attrs.lastModifiedTime().equals(after.lastModifiedTime()) || attrs.size() != after.size()) {
                    throw new IOException("source file changed");
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void checkPath(Path file, BasicFileAttributes attrs) throws IOException {
        String name = file.getFileName().toString();
        if (attrs.isSymbolicLink() || attrs.isOther() || BackupPaths.reparse(file) || !file.equals(file.toRealPath())
                || name.contains("\\")
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new BackupProblem("Хранилище содержит ссылки, специальные файлы или непереносимое имя.");
        }
    }

    private void folder(String name) throws IOException {
        output.putNextEntry(new ZipEntry(name + "/"));
        output.closeEntry();
    }

    void writeFile(String name, Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file, BackupPaths.NO_LINK)) {
            write(name, input);
        }
    }

    void config(Properties properties) throws IOException {
        var bytes = new ByteArrayOutputStream();
        properties.store(bytes, "EngFlow recovery settings; passwords and encryption keys are never included");
        write("restore.properties", new ByteArrayInputStream(bytes.toByteArray()));
    }

    private void write(String name, InputStream input) throws IOException {
        output.putNextEntry(new ZipEntry(name));
        var digest = sha256();
        try (var source = new DigestInputStream(input, digest)) {
            source.transferTo(output);
        }
        output.closeEntry();
        hashes.put(name, HexFormat.of().formatHex(digest.digest()));
    }

    boolean hasFile(String name) {
        return hashes.containsKey(name);
    }

    Map<String, String> manifest() throws IOException {
        var lines = new ArrayList<String>();
        hashes.forEach((name, hash) -> lines.add(hash + "  " + name));
        write("SHA256SUMS", new ByteArrayInputStream((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8)));
        return Map.copyOf(hashes);
    }

    static void verify(Path archive, Map<String, String> expected) throws IOException {
        var remaining = new HashMap<>(expected);
        try (var zip = new ZipFile(archive.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (!entry.isDirectory()) {
                    var digest = sha256();
                    try (var input = new DigestInputStream(zip.getInputStream(entry), digest)) {
                        input.transferTo(OutputStream.nullOutputStream());
                    }
                    if (!HexFormat.of().formatHex(digest.digest()).equals(remaining.remove(entry.getName()))) {
                        throw new IOException("archive checksum mismatch");
                    }
                }
            }
        }
        if (!remaining.isEmpty()) {
            throw new IOException("incomplete archive");
        }
    }

    @Override
    public void close() throws IOException {
        output.close();
    }
}
