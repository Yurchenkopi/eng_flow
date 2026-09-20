package ru.yurch.engflow.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileStorageServiceTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void freeNameHasNoSuffixAndCollisionsUseSequentialNumbers() throws Exception {
        FileStorageService storage = storage();
        MockMultipartFile upload = new MockMultipartFile(
                "file", "source.PDF", "application/pdf", "invoice-data".getBytes());

        StoredFile first = storage.store(upload, "invoices", List.of("2026", "ООО / Поставщик"), "Счет № 1/2");
        StoredFile second = storage.store(upload, "invoices", List.of("2026", "ООО / Поставщик"), "Счет № 1/2");
        StoredFile third = storage.store(upload, "invoices", List.of("2026", "ООО / Поставщик"), "Счет № 1/2");

        assertThat(first.storageKey()).isEqualTo("invoices/2026/ООО _ Поставщик/Счет № 1_2.pdf");
        assertThat(second.storageKey()).isEqualTo("invoices/2026/ООО _ Поставщик/Счет № 1_2_1.pdf");
        assertThat(third.storageKey()).isEqualTo("invoices/2026/ООО _ Поставщик/Счет № 1_2_2.pdf");
        assertThat(first.displayFileName()).isEqualTo("Счет № 1_2.pdf");
        assertThat(second.displayFileName()).isEqualTo("Счет № 1_2_1.pdf");
        assertThat(storage.resolveStorageKey(first.storageKey())).startsWith(temporaryDirectory.toAbsolutePath());
        assertThat(storage.resource(first.storageKey()).getContentAsByteArray()).isEqualTo("invoice-data".getBytes());
    }

    @Test
    void replacementUsesOwnNameAndChangesContentOnlyAfterSuccessfulUpload() throws Exception {
        FileStorageService storage = storage();
        MockMultipartFile original = new MockMultipartFile("file", "source.pdf", "application/pdf", "old".getBytes());
        StoredFile first = storage.store(original, "invoices", List.of("2026", "Поставщик"), "Счет 1");

        MockMultipartFile replacement = new MockMultipartFile("file", "new.pdf", "application/pdf", "new".getBytes());
        StoredFile replaced = storage.replace(
                replacement, "invoices", List.of("2026", "Поставщик"), "Счет 1", first.storageKey());

        assertThat(replaced.storageKey()).isEqualTo(first.storageKey());
        assertThat(replaced.storageKey()).doesNotContain("_1.pdf");
        assertThat(storage.resource(replaced.storageKey()).getContentAsByteArray()).isEqualTo("new".getBytes());
    }

    @Test
    void replacementKeepsOwnNumericSuffixWhenBaseNameBelongsToAnotherFile() throws Exception {
        FileStorageService storage = storage();
        MockMultipartFile original = new MockMultipartFile("file", "source.pdf", "application/pdf", "old".getBytes());
        storage.store(original, "invoices", List.of("2026", "Поставщик"), "Счет 1");
        StoredFile collision = storage.store(original, "invoices", List.of("2026", "Поставщик"), "Счет 1");

        MockMultipartFile replacement = new MockMultipartFile("file", "new.pdf", "application/pdf", "new".getBytes());
        StoredFile replaced = storage.replace(
                replacement, "invoices", List.of("2026", "Поставщик"), "Счет 1", collision.storageKey());

        assertThat(replaced.storageKey()).isEqualTo(collision.storageKey());
        assertThat(replaced.storageKey()).endsWith("_1.pdf");
        assertThat(storage.resource(replaced.storageKey()).getContentAsByteArray()).isEqualTo("new".getBytes());
    }

    @Test
    void failedReplacementKeepsExistingFileUntouched() throws Exception {
        FileStorageService storage = storage();
        MockMultipartFile original = new MockMultipartFile("file", "source.pdf", "application/pdf", "old".getBytes());
        StoredFile first = storage.store(original, "invoices", List.of("2026", "Поставщик"), "Счет 2");
        MockMultipartFile broken = new MockMultipartFile("file", "new.pdf", "application/pdf", "new".getBytes()) {

            @Override
            public InputStream getInputStream() throws IOException {
                throw new IOException("upload failed");
            }
        };

        assertThatThrownBy(() -> storage.replace(
                broken, "invoices", List.of("2026", "Поставщик"), "Счет 2", first.storageKey()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(storage.resource(first.storageKey()).getContentAsByteArray()).isEqualTo("old".getBytes());
    }

    @Test
    void rejectsTraversalAndAbsoluteStorageKeys() {
        FileStorageService storage = storage();

        assertThatThrownBy(() -> storage.resolveStorageKey("../secret.pdf"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolveStorageKey("invoices\\secret.pdf"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolveStorageKey(temporaryDirectory.resolve("secret.pdf").toString()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingManagedFileIsReportedWithoutDeleteFailure() {
        FileStorageService storage = storage();

        assertThat(storage.exists("invoices/2026/missing.pdf")).isFalse();
        assertThatCode(() -> storage.delete("invoices/2026/missing.pdf")).doesNotThrowAnyException();
        assertThat(Files.exists(temporaryDirectory.resolve("invoices/2026/missing.pdf"))).isFalse();
    }

    private FileStorageService storage() {
        return new FileStorageService(temporaryDirectory.toString(), temporaryDirectory.resolve("legacy").toString());
    }
}
