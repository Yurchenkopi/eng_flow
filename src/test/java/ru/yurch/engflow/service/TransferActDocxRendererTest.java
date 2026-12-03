package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import org.junit.jupiter.api.Test;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

import static org.assertj.core.api.Assertions.assertThat;

class TransferActDocxRendererTest {

    @Test
    void rendersTheSameTemplateStructureAsPdf() throws Exception {
        byte[] bytes = new TransferActExportService().docx(act(2));
        Path directory = Path.of("target/act-export-qa");
        Files.createDirectories(directory);
        Files.write(directory.resolve("sample.docx"), bytes);

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            assertThat(document.getDocument().getBody().getSectPr().getPgSz().getW())
                    .isEqualTo(java.math.BigInteger.valueOf(12242));
            assertThat(document.getDocument().getBody().getSectPr().getPgSz().getH())
                    .isEqualTo(java.math.BigInteger.valueOf(15842));
            assertThat(document.getTables()).hasSize(2);

            String text = documentText(document);
            assertThat(text).contains(
                    "Акт приема-передачи изделий №1/2026",
                    "ООО «ИОНТЕК-нано» передает ООО «Вакуумная керамика» следующие позиции:",
                    "Обозначение заготовки",
                    "Применяется для",
                    "Общее кол-во заготовок одного типоразмера",
                    "Номер заказа/Номер цеховой",
                    "ИТ342.01.01.103",
                    "ИТ342.01.02.003",
                    "Сдал _______________",
                    "Принял _______________",
                    "дата: 26.08.2026",
                    "дата: 27.08.2026");
            assertThat(text).doesNotContain("Для передачи изделий в цех", "Куда передается", "Проект:");

            XWPFTable items = document.getTables().get(0);
            assertThat(items.getNumberOfRows()).isEqualTo(3);
            assertThat(items.getRow(0).getTableCells()).hasSize(6);
            assertThat(cellTexts(items.getRow(0).getTableCells())).containsExactly(
                    "№",
                    "Обозначение заготовки",
                    "Применяется для",
                    "Количество",
                    "Общее кол-во заготовок одного типоразмера",
                    "Номер заказа/Номер цеховой");
            assertThat(items.getRow(1).getCell(4).getText()).isEqualTo("1");
            assertThat(items.getRow(2).getCell(4).getText()).isEqualTo("1");
            assertTimesNewRoman(document);
        }
    }

    @Test
    void longActKeepsAllRowsAndRepeatingTableHeader() throws Exception {
        try (XWPFDocument document = new XWPFDocument(
                new ByteArrayInputStream(new TransferActExportService().docx(act(130))))) {
            XWPFTable items = document.getTables().get(0);
            assertThat(items.getNumberOfRows()).isEqualTo(131);
            assertThat(items.getRow(0).isRepeatHeader()).isTrue();
            for (int index = 0; index < 130; index++) {
                assertThat(documentText(document)).contains("ROW" + index + "END");
            }
            assertThat(documentText(document)).contains("Сдал", "Принял", "26.08.2026", "27.08.2026");
        }
    }

    @Test
    void equalDesignationsShareOneMergedTotalCell() throws Exception {
        TransferAct act = act(2);
        String designation = act.getItems().getFirst().getSourceDesignation();
        act.getItems().get(1).getProjectItemAllocation().getProjectItem().getCatalogItem().setDesignation(designation);
        act.getItems().getFirst().setQuantity(new BigDecimal("4"));
        act.getItems().get(1).setQuantity(new BigDecimal("22"));

        try (XWPFDocument document = new XWPFDocument(
                new ByteArrayInputStream(new TransferActExportService().docx(act)))) {
            XWPFTable items = document.getTables().getFirst();
            assertThat(items.getRow(1).getCell(4).getText()).isEqualTo("26");
            assertThat(items.getRow(2).getCell(4).getText()).isEmpty();
            assertThat(items.getRow(1).getCell(4).getCTTc().getTcPr().getVMerge().getVal()).isEqualTo(STMerge.RESTART);
            assertThat(items.getRow(2).getCell(4).getCTTc().getTcPr().getVMerge().getVal()).isEqualTo(STMerge.CONTINUE);
        }
    }

    private String documentText(XWPFDocument document) {
        StringBuilder result = new StringBuilder();
        document.getParagraphs().forEach(paragraph -> result.append(paragraph.getText()).append(' '));
        for (XWPFTable table : document.getTables()) {
            table.getRows().forEach(row -> row.getTableCells()
                    .forEach(cell -> result.append(cell.getText().replace('\n', ' ')).append(' ')));
        }
        return normalizeText(result.toString());
    }

    private List<String> cellTexts(List<XWPFTableCell> cells) {
        return cells.stream().map(cell -> normalizeText(cell.getText())).toList();
    }

    private String normalizeText(String value) {
        return value.replaceAll("\\s+", " ").replaceAll("- ", "-").replaceAll("/ ", "/").trim();
    }

    private void assertTimesNewRoman(XWPFDocument document) {
        document.getParagraphs().forEach(this::assertTimesNewRoman);
        document.getTables().stream()
                .flatMap(table -> table.getRows().stream())
                .flatMap(row -> row.getTableCells().stream())
                .flatMap(cell -> cell.getParagraphs().stream())
                .forEach(this::assertTimesNewRoman);
    }

    private void assertTimesNewRoman(XWPFParagraph paragraph) {
        paragraph.getRuns().forEach(run -> assertThat(run.getFontFamily()).isEqualTo("Times New Roman"));
    }

    private TransferAct act(int count) {
        TransferAct act = new TransferAct();
        act.setNumber(1);
        act.setYear(2026);
        act.setDeliveredDate(LocalDate.of(2026, 8, 26));
        act.setReceivedDate(LocalDate.of(2026, 8, 27));
        act.setDeliveredBy("Иванов И.И.");
        act.setReceivedBy("Петров П.П.");
        for (int index = 0; index < count; index++) {
            CatalogItem catalog = new CatalogItem();
            catalog.setId((long) index);
            catalog.setDesignation(count == 2
                    ? (index == 0 ? "ИТ342.01.01.103" : "ИТ342.01.02.003")
                    : "ROW" + index + "END");
            ProjectItem item = new ProjectItem();
            item.setCatalogItem(catalog);
            ProjectItemAllocation allocation = new ProjectItemAllocation();
            allocation.setProjectItem(item);
            TransferActItem line = new TransferActItem();
            line.setProjectItemAllocation(allocation);
            line.setAppliesFor(catalog.getDesignation());
            line.setQuantity(BigDecimal.ONE);
            act.getItems().add(line);
        }
        return act;
    }
}
