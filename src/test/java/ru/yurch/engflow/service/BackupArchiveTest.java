package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BackupArchiveTest {

    @TempDir
    Path temporary;

    @Test
    void includesOriginalBytesOfBothStoresAndChecksEveryHash() throws Exception {
        Path storage = Files.createDirectory(temporary.resolve("documents"));
        Path legacy = Files.createDirectory(temporary.resolve("old"));
        Files.writeString(Files.createDirectory(storage.resolve("счета")).resolve("пример.pdf"), "managed test data");
        Files.writeString(legacy.resolve("old.pdf"), "legacy test data");
        Files.createDirectory(storage.resolve("empty"));
        Path target = temporary.resolve("payload.zip");
        Map<String, String> expected;
        try (var writer = new BackupArchive(target)) {
            writer.storage(storage, "storage");
            writer.storage(legacy, "legacy-invoices");
            writer.config(new Properties());
            assertThat(writer.hasFile("storage/счета/пример.pdf")).isTrue();
            assertThat(writer.hasFile("legacy-invoices/old.pdf")).isTrue();
            expected = writer.manifest();
        }
        BackupArchive.verify(target, expected);
        try (var zip = new ZipFile(target.toFile())) {
            assertThat(zip.getEntry("storage/empty/").isDirectory()).isTrue();
            assertThat(new String(zip.getInputStream(zip.getEntry("legacy-invoices/old.pdf")).readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("legacy test data");
            assertThat(new String(zip.getInputStream(zip.getEntry("SHA256SUMS")).readAllBytes(), StandardCharsets.UTF_8))
                    .contains("  storage/счета/пример.pdf\n", "  legacy-invoices/old.pdf\n");
        }
        assertThatThrownBy(() -> BackupArchive.verify(target, Map.of("unknown", "bad hash"))).isInstanceOf(IOException.class);
    }

    @Test
    void forbidsRecursiveDirectoryAndAmbiguousLegacyPlacement() {
        Path repository = temporary.resolve("repository");
        assertThatThrownBy(() -> BackupPaths.repository(repository.toString(), temporary, temporary.resolve("old")))
                .isInstanceOf(BackupProblem.class);
        assertThatThrownBy(() -> BackupPaths.repository(repository.toString(), temporary.resolve("data"), temporary))
                .isInstanceOf(BackupProblem.class);
        assertThatThrownBy(() -> BackupPaths.repository("relative", temporary.resolve("a"), temporary.resolve("b")))
                .isInstanceOf(BackupProblem.class);
    }

    @Test
    void acceptsOnlyExplicitSingleTargetWithoutHiddenCredentialsOrSslDowngrade() {
        assertThat(BackupPostgres.target("jdbc:postgresql://localhost:55432/demo"))
                .isEqualTo(new BackupPostgres.Target("localhost", 55432, "demo"));
        assertThat(BackupPostgres.target("jdbc:postgresql://[::1]/demo"))
                .isEqualTo(new BackupPostgres.Target("::1", 5432, "demo"));
        for (String invalid : java.util.List.of("jdbc:h2:mem:demo", "jdbc:postgresql://u:dummy@host/demo",
                "jdbc:postgresql://host/demo?sslmode=verify-full", "jdbc:postgresql://first,second/demo",
                "jdbc:postgresql://host/x%2Fy", "jdbc:postgresql://host:99999/demo", "jdbc:postgresql://host/x=db")) {
            assertThatThrownBy(() -> BackupPostgres.target(invalid)).isInstanceOf(BackupProblem.class).hasMessageNotContaining("dummy");
        }
    }
}
