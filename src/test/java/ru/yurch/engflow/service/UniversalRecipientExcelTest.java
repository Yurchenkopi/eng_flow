package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UniversalRecipientExcelTest {

    @Test
    void importsOneHundredRowsWithRecognizedHeadersAndSkipsCaseInsensitiveDuplicates() throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet("Рассылка");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Имя");
            header.createCell(1).setCellValue("Email");
            for (int i = 0; i < 100; i++) {
                var row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue("Получатель " + i);
                row.createCell(1).setCellValue("user" + i + "@example.test");
            }
            sheet.createRow(101).createCell(1).setCellValue("USER0@example.test");
            var result = UniversalRecipientExcel.read(file(workbook, "list.xlsx"));
            assertThat(result.addresses()).hasSize(100);
            assertThat(result.addresses().getFirst()).isEqualTo(new UniversalRecipientExcel.Address("user0@example.test", "Получатель 0"));
            assertThat(result.addresses().getLast().email()).isEqualTo("user99@example.test");
            assertThat(result.duplicates()).isEqualTo(1);
            sheet.createRow(102).createCell(1).setCellValue("new@example.test");
            assertThatThrownBy(() -> UniversalRecipientExcel.read(file(workbook, "list.xlsx")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("100");
        }
    }

    @Test
    void importsHeaderlessXlsWithOptionalNamesAndBlankRows() throws Exception {
        try (var workbook = new HSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(1).createCell(0).setCellValue("ONE@example.test");
            var row = sheet.createRow(3);
            row.createCell(0).setCellValue("two@example.test");
            row.createCell(1).setCellValue(" Анна ");
            var result = UniversalRecipientExcel.read(file(workbook, "list.xls"));
            assertThat(result.addresses()).containsExactly(new UniversalRecipientExcel.Address("one@example.test", ""),
                    new UniversalRecipientExcel.Address("two@example.test", "Анна"));
        }
    }

    @Test
    void invalidRowsAndFormulaAreRejectedWithRowNumberWithoutPartialImport() throws Exception {
        try (var workbook = new XSSFWorkbook()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("Email");
            sheet.createRow(1).createCell(0).setCellValue("one@example.test");
            var invalid = sheet.createRow(2).createCell(0);
            invalid.setCellValue("not-an-address");
            assertThatThrownBy(() -> UniversalRecipientExcel.read(file(workbook, "list.xlsx")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Строка 3");
            invalid.setCellFormula("\"two@example.test\"");
            assertThatThrownBy(() -> UniversalRecipientExcel.read(file(workbook, "list.xlsx")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Строка 3", "формул");
        }
        assertThatThrownBy(() -> UniversalRecipientExcel.read(new MockMultipartFile("file", "a.xlsx", "", new byte[]{1, 2, 3})))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MockMultipartFile file(Workbook workbook, String name) throws Exception {
        var bytes = new ByteArrayOutputStream();
        workbook.write(bytes);
        return new MockMultipartFile("file", name, "application/octet-stream", bytes.toByteArray());
    }
}
