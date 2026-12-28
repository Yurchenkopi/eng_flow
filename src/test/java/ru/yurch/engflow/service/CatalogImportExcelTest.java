package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import ru.yurch.engflow.service.CatalogImportExcel.Mapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogImportExcelTest {

    private final CatalogImportExcel parser = new CatalogImportExcel();

    @Test
    void exactNamedSheetNumericCodesAndCachedFormulasAreReadWithoutOtherSheet() throws Exception {
        byte[] bytes;
        try (var book = new XSSFWorkbook()) {
            var unrelated = book.createSheet("Скрытый лист");
            unrelated.createRow(0).createCell(0).setCellValue(7);
            unrelated.createRow(CatalogImportExcel.MAX_ROWS + 10).createCell(0).setCellValue("Не импортировать");
            var sheet = book.createSheet(CatalogImportExcel.SHEET);
            book.setSheetHidden(0, true);
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("#");
            header.createCell(1).setCellValue(" Обозначение ");
            header.createCell(2).setCellValue("НАИМЕНОВАНИЕ");
            header.createCell(3).setCellValue("Количество");
            header.createCell(4).setCellValue("Поставщик");
            var first = sheet.createRow(1);
            first.createCell(0).setCellValue(1);
            first.createCell(1).setCellValue(123456789012345d);
            first.createCell(2).setCellValue("Трубка\n  test  ");
            var formula = first.createCell(3);
            formula.setCellFormula("'Скрытый лист'!A1+1");
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formula);
            first.createCell(4).setCellValue("Поставщик А\nПоставщик Б");
            first.createCell(5).setCellValue("Лишний столбец");
            var third = sheet.createRow(3);
            var code = third.createCell(1);
            code.setCellValue(123);
            var style = book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("000000"));
            code.setCellStyle(style);
            third.createCell(2).setCellValue("Шайба");
            third.createCell(3).setCellValue("3 м");
            var fourth = sheet.createRow(4);
            fourth.createCell(1).setCellValue("  000045-К/F+1  ");
            fourth.createCell(2).setCellValue("Фитинг");
            bytes = write(book);
        }
        var inspection = parser.inspect(bytes, "folder/test.xlsx");
        assertThat(inspection.fileName()).isEqualTo("test.xlsx");
        assertThat(inspection.mapping()).isEqualTo(new Mapping(1, 2, 3, 4, 5));
        assertThat(inspection.rowCount()).isEqualTo(3);
        assertThat(inspection.columns()).hasSize(6);
        assertThat(inspection.columns().get(1).letter()).isEqualTo("B");
        assertThat(inspection.signature()).hasSize(64);
        var rows = parser.read(bytes, "test.xlsx", inspection.mapping());
        assertThat(rows).hasSize(3);
        assertThat(rows.getFirst().rowNumber()).isEqualTo(2);
        assertThat(rows.getFirst().designation()).isEqualTo("123456789012345");
        assertThat(rows.getFirst().name()).isEqualTo("Трубка test");
        assertThat(rows.getFirst().quantity()).isEqualTo("8");
        assertThat(CatalogImportExcel.suppliers(rows.getFirst().supplier()).names())
                .containsExactly("Поставщик А", "Поставщик Б");
        assertThat(rows.get(1).designation()).isEqualTo("000123");
        assertThat(rows.get(1).quantity()).isEqualTo("3 м");
        assertThat(rows.get(2).designation()).isEqualTo("000045-К/F+1");
        assertThat(rows.get(2).quantity()).isEmpty();
    }

    @Test
    void manualMappingAndSignatureDoNotDependOnDataRows() throws Exception {
        byte[] first = manualFile("ID-00023");
        byte[] second = manualFile("ID-00111");
        var firstInfo = parser.inspect(first, "one.xlsx");
        var secondInfo = parser.inspect(second, "two.xlsx");
        assertThat(firstInfo.mapping()).isNull();
        assertThat(firstInfo.signature()).isEqualTo(secondInfo.signature());
        var mapped = new Mapping(3, 4, 2, 1, null);
        var row = parser.read(first, "one.xlsx", mapped).getFirst();
        assertThat(row.rowNumber()).isEqualTo(4);
        assertThat(row.designation()).isEqualTo("ID-00023");
        assertThat(row.quantity()).isEqualTo("2.75");
        assertThatThrownBy(() -> parser.read(first, "one.xlsx", new Mapping(3, 4, 4, 1, null)))
                .hasMessageContaining("разные");
        assertThatThrownBy(() -> parser.read(first, "one.xlsx", new Mapping(3, 5, 2, 1, null)))
                .hasMessageContaining("существующие столбцы");
    }

    @Test
    void errorOrUncachedFormulaCannotSilentlyReplaceMappedName() throws Exception {
        byte[] bytes;
        try (var book = new XSSFWorkbook()) {
            var sheet = book.createSheet(CatalogImportExcel.SHEET);
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Обозначение");
            header.createCell(1).setCellValue("Наименование");
            header.createCell(2).setCellValue("Количество");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("M-1");
            var name = row.createCell(1);
            name.setCellFormula("1/0");
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(name);
            var quantity = row.createCell(2);
            quantity.setCellFormula("1+1");
            if (quantity.getCTCell().isSetV()) {
                quantity.getCTCell().unsetV();
            }
            row.createCell(3).setCellValue("Изделие");
            bytes = write(book);
        }
        assertThat(parser.inspect(bytes, "formula.xlsx").warnings()).anyMatch(w -> w.contains("сохранённого"));
        assertThatThrownBy(() -> parser.read(bytes, "formula.xlsx", new Mapping(1, 1, 2, 3, null)))
                .hasMessageContaining("строка 2", "Наименование");
        var quantityUnknown = parser.read(bytes, "formula.xlsx", new Mapping(1, 1, 4, 3, null)).getFirst();
        assertThat(quantityUnknown.quantity()).contains("нет результата формулы");
        assertThat(CatalogImportExcel.unitHint(quantityUnknown.name(), quantityUnknown.quantity()).review()).isTrue();
    }

    @Test
    void binaryXlsExactSheetAndBlankSupplierAreSupported() throws Exception {
        byte[] bytes;
        try (var book = new HSSFWorkbook()) {
            var sheet = book.createSheet(CatalogImportExcel.SHEET);
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Обозначение");
            header.createCell(1).setCellValue("Наименование");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue(42d);
            row.createCell(1).setCellValue("Болт");
            bytes = write(book);
        }
        var info = parser.inspect(bytes, "legacy.xls");
        var row = parser.read(bytes, "legacy.xls", info.mapping()).getFirst();
        assertThat(row.designation()).isEqualTo("42");
        assertThat(row.supplier()).isEmpty();
        assertThat(row.quantity()).isEmpty();
    }

    @Test
    void missingTargetSheetOrOversizedFileIsRejected() throws Exception {
        byte[] bytes;
        try (var book = new XSSFWorkbook()) {
            book.createSheet("Другой лист").createRow(0).createCell(0).setCellValue("Не импортировать");
            bytes = write(book);
        }
        assertThatThrownBy(() -> parser.inspect(bytes, "wrong.xlsx")).hasMessageContaining("не найден");
        assertThatThrownBy(() -> parser.inspect(new byte[CatalogImportExcel.MAX_BYTES + 1], "large.xlsx"))
                .hasMessageContaining("10 МБ");
        assertThatThrownBy(() -> parser.inspect(new byte[]{1, 2, 3}, "invalid.xlsx")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void safeNormalizationAndSupplierUnitHintsDoNotInferUnprovenFacts() {
        assertThat(CatalogImportExcel.normalize("  KF25\u00A0  CLA\n")).isEqualTo("kf25 cla");
        assertThat(CatalogImportExcel.normalize("AB-12")).isNotEqualTo(CatalogImportExcel.normalize("AB12"));
        assertThat(CatalogImportExcel.normalize("A")).isNotEqualTo(CatalogImportExcel.normalize("А"));
        assertThat(CatalogImportExcel.suppliers("ООО «Ромашка, Б»; Склад\nсклад").names())
                .containsExactly("ООО «Ромашка, Б»", "Склад");
        assertThat(CatalogImportExcel.suppliers("ООО «Ромашка, Б»; Склад").ambiguous()).isFalse();
        assertThat(CatalogImportExcel.suppliers("Первый / Второй, Третий").ambiguous()).isTrue();
        assertThat(CatalogImportExcel.suppliers("Первый / Второй, Третий").names()).containsExactly("Первый", "Второй", "Третий");
        assertThat(CatalogImportExcel.unitHint("Двигатель", "1").review()).isFalse();
        assertThat(CatalogImportExcel.unitHint("Двигатель", "").unit()).isEqualTo("шт.");
        assertThat(CatalogImportExcel.unitHint("Кабель-канал", "12,26").unit()).isEqualTo("м");
        assertThat(CatalogImportExcel.unitHint("Трубка, бухта 20 м", "0,25").review()).isTrue();
        assertThat(CatalogImportExcel.unitHint("Профиль 60×60", "10600").review()).isTrue();
        assertThat(CatalogImportExcel.unitHint("Трубка", "3 м").unit()).isEqualTo("м");
        assertThat(CatalogImportExcel.unitHint("Изделие", "500 мм").unit()).isEqualTo("мм");
        assertThat(CatalogImportExcel.unitHint("Изделие", "2,75").unit()).isEqualTo("шт.");
        assertThat(CatalogImportExcel.unitHint("Изделие", "2,75").review()).isTrue();
    }

    private static byte[] manualFile(String id) throws IOException {
        try (var book = new XSSFWorkbook()) {
            var sheet = book.createSheet(CatalogImportExcel.SHEET);
            var header = sheet.createRow(2);
            var values = List.of("Кол-во", "Описание произвольное", "Примечание", "Внутренний код");
            for (int i = 0; i < values.size(); i++) {
                header.createCell(i).setCellValue(values.get(i));
            }
            var row = sheet.createRow(3);
            row.createCell(0).setCellValue(2.75);
            row.createCell(1).setCellValue("Фитинг");
            row.createCell(3).setCellValue(id);
            return write(book);
        }
    }

    private static byte[] write(Workbook workbook) throws IOException {
        var stream = new ByteArrayOutputStream();
        workbook.write(stream);
        return stream.toByteArray();
    }
}
