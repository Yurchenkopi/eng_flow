package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

class MaintenanceFilesTest {

    @TempDir
    Path temp;

    @Test
    void deletesOnlyExactIdentifiedFilesAndRechecksContent() throws Exception {
        var db = mock(JdbcTemplate.class);
        when(db.queryForObject("select current_schema", String.class)).thenReturn("public");
        var files = new MaintenanceFiles(temp.toString(), temp.resolve("legacy").toString(), db);
        String first = "invoices/2026/А/счёт.pdf";
        String changed = "projects/ИТ123/Запросы/Запрос_2026.xlsx";
        var a = files.resolve("invoice", first);
        var b = files.resolve("rfq", changed);
        var unknown = a.resolveSibling("оставить.pdf");
        Files.createDirectories(a.getParent());
        Files.createDirectories(b.getParent());
        Files.writeString(a, "invoice");
        Files.writeString(b, "first");
        Files.writeString(unknown, "keep");
        when(db.queryForList(contains("supplier_invoices"), eq(String.class))).thenReturn(List.of(first, first));
        when(db.queryForList(contains("supplier_requests"), eq(String.class))).thenReturn(List.of(changed));
        var plan = files.plan(new MaintenanceCatalog(db), true);
        assertThat(plan).hasSize(2);
        Files.writeString(b, "other");
        assertThat(files.removeVerified(plan)).isOne();
        assertThat(a).doesNotExist();
        assertThat(b).hasContent("other");
        assertThat(unknown).hasContent("keep");
        assertThat(files.removeVerified(Map.of())).isZero();
    }

    @Test
    void rejectsTraversalDevicesForeignCategoriesAndConfiguration() throws Exception {
        var files = new MaintenanceFiles(temp.toString(), temp.resolve("legacy").toString(), mock(JdbcTemplate.class));
        for (String invalid : List.of("../private.txt", "invoices/2026/../config", "backups/archive.zip", "invoices/2026/А/CON.txt",
                "invoices/2026/А/a.pdf:ads", "invoices/2026/А/.secret", "private.key", "invoices\\2026\\supplier\\a.pdf")) {
            assertThatThrownBy(() -> files.resolve("invoice", invalid)).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> files.resolve("rfq", "projects/ИТ123/Накладные/f.xlsx")).isInstanceOf(IOException.class);
        Files.writeString(temp.resolve("settings.pdf"), "system document");
        assertThatThrownBy(() -> files.resolve("invoice", "settings.pdf")).isInstanceOf(IOException.class);
        assertThat(files.resolve("invoice", "счёт.pdf")).isEqualTo(temp.resolve("legacy").resolve("счёт.pdf"));
    }
}
