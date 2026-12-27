package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import ru.yurch.engflow.service.RfqDocuments.Context;
import ru.yurch.engflow.service.RfqDocuments.Row;

class RfqDocumentNumberingTest {

    private static final Context CONTEXT = new Context("П-01", "Д-07", "Автор", "", LocalDate.of(2026, 12, 27));
    private static final List<Row> SOURCE = List.of(
            new Row(18, "К-2", "Кольцо", "шт.", new BigDecimal("2.0000")),
            new Row(7, "Л-1", "Лента", "м", new BigDecimal("2.1250")),
            new Row(18, "К-2", "Кольцо", "шт.", new BigDecimal("3.0000")));

    @Test
    void numbersFollowFinalRowsInHtmlTextAndHints() {
        var rows = RfqDocuments.aggregate(SOURCE);
        var letter = RfqDocuments.render("Тема", "{{items}}", "HTML", "", "", CONTEXT, rows);
        String html = letter.html().replaceAll("<(th|td) [^>]+>", "<$1>");
        assertThat(html).contains("<tr><th>№</th><th>Обозначение</th><th>Наименование</th><th>Количество</th></tr>",
                "<tr><td>1</td><td>К-2</td><td>Кольцо</td><td>5 шт.</td></tr>",
                "<tr><td>2</td><td>Л-1</td><td>Лента</td><td>2,125 м</td></tr>").doesNotContain("<td>3</td>");
        assertThat(letter.plain()).isEqualTo("№\tОбозначение\tНаименование\tКоличество\n1\tК-2\tКольцо\t5 шт."
                + "\n2\tЛ-1\tЛента\t2,125 м");
        assertThat(RfqDocuments.hints("", "", CONTEXT, rows)).containsEntry("items", "1. К-2 Кольцо: 5 шт.\n2. Л-1 Лента: 2,125 м");
        var filtered = RfqDocuments.render("Тема", "{{items}}", "HTML", "", "", CONTEXT, List.of(rows.getLast()));
        assertThat(filtered.plain()).endsWith("\n1\tЛ-1\tЛента\t2,125 м").doesNotContain("Кольцо");
    }

    @Test
    void workbookUsesSameNumberedRowsAndKeepsQuantitiesNumeric() throws Exception {
        var rows = RfqDocuments.aggregate(SOURCE);
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(RfqDocuments.workbook(rows)))) {
            var sheet = book.getSheetAt(0);
            var headers = sheet.getRow(0);
            assertThat(headers.getPhysicalNumberOfCells()).isEqualTo(4);
            assertThat(headers.getCell(0).getStringCellValue()).isEqualTo("№");
            assertThat(headers.getCell(3).getStringCellValue()).isEqualTo("Количество");
            assertThat(sheet.getLastRowNum()).isEqualTo(2);
            for (int i = 1; i <= rows.size(); i++) {
                var row = sheet.getRow(i);
                assertThat(row.getCell(0).getCellType()).isEqualTo(CellType.NUMERIC);
                assertThat(row.getCell(0).getNumericCellValue()).isEqualTo(i);
                assertThat(row.getCell(1).getStringCellValue()).isEqualTo(rows.get(i - 1).designation());
                assertThat(row.getCell(2).getStringCellValue()).isEqualTo(rows.get(i - 1).name());
                var quantity = row.getCell(3);
                assertThat(quantity.getCellType()).isEqualTo(CellType.NUMERIC);
                assertThat(quantity.getNumericCellValue()).isEqualTo(rows.get(i - 1).quantity().doubleValue());
                assertThat(quantity.getCellStyle().getDataFormatString()).contains(rows.get(i - 1).unit());
            }
        }
    }

    @Test
    void legacyFormatDoesNotInventNumbersWhenRevisingAnOlderDraft() throws Exception {
        var rows = RfqDocuments.aggregate(SOURCE);
        var letter = RfqDocuments.render("Тема", "{{items}}", "HTML", "", "", CONTEXT, rows, false);
        assertThat(letter.plain()).isEqualTo("Обозначение\tНаименование\tКоличество\nК-2\tКольцо\t5 шт.\nЛ-1\tЛента\t2,125 м");
        assertThat(letter.html()).doesNotContain(">№</th>", ">1</td>", ">2</td>");
        assertThat(RfqDocuments.hints("", "", CONTEXT, rows, false)).containsEntry("items", "К-2 Кольцо: 5 шт.\nЛ-1 Лента: 2,125 м");
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(RfqDocuments.workbook(rows, false)))) {
            var sheet = book.getSheetAt(0);
            assertThat(sheet.getRow(0).getPhysicalNumberOfCells()).isEqualTo(3);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("К-2");
            assertThat(sheet.getRow(1).getCell(2).getNumericCellValue()).isEqualTo(5);
        }
    }
}
