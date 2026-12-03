package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.format.DateTimeFormatter;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.TableRowAlign;
import org.apache.poi.xwpf.usermodel.TableRowHeightRule;
import org.apache.poi.xwpf.usermodel.TableWidthType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

/**
 * Word rendering matching the supplied transfer-act template and PDF export.
 */
final class TransferActDocxRenderer {

    private static final int TABLE_WIDTH = 9800;
    private static final int SIGNATURE_TABLE_WIDTH = 9980;
    private static final int[] COLUMNS = {498, 2191, 2257, 1499, 1652, 1703};
    private static final String[] HEADERS = {
            "№",
            "Обозначение\nзаготовки",
            "Применяется для",
            "Количество",
            "Общее кол-\nво заготовок\nодного\nтипоразмера",
            "Номер\nзаказа/\nНомер\nцеховой"};
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private TransferActDocxRenderer() {
    }

    static byte[] render(TransferAct act) {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            configurePage(document);
            String sender = System.getProperty("engflow.act.sender", "ООО «ИОНТЕК-нано»");
            String receiver = organizationName(act);
            paragraph(document, "Акт приема-передачи изделий №" + act.getDisplayNumber(), 14, true,
                    ParagraphAlignment.CENTER, 0, 240);
            paragraph(document, sender + " передает " + receiver + " следующие позиции:", 14, false,
                    ParagraphAlignment.LEFT, 709, 300);
            itemsTable(document, act);
            signatures(document, act, sender, receiver);
            document.write(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось сформировать DOCX акта", exception);
        }
    }

    private static void configurePage(XWPFDocument document) {
        CTSectPr section = document.getDocument().getBody().addNewSectPr();
        CTPageSz size = section.addNewPgSz();
        size.setW(BigInteger.valueOf(12242));
        size.setH(BigInteger.valueOf(15842));
        CTPageMar margins = section.addNewPgMar();
        margins.setTop(BigInteger.valueOf(284));
        margins.setLeft(BigInteger.valueOf(1418));
        margins.setRight(BigInteger.valueOf(842));
        margins.setBottom(BigInteger.ZERO);
        margins.setHeader(BigInteger.ZERO);
        margins.setFooter(BigInteger.ZERO);
        margins.setGutter(BigInteger.ZERO);
    }

    private static void paragraph(
            XWPFDocument document,
            String value,
            int size,
            boolean bold,
            ParagraphAlignment alignment,
            int firstLine,
            int after) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setAlignment(alignment);
        paragraph.setIndentationFirstLine(firstLine);
        paragraph.setSpacingAfter(after);
        paragraph.setSpacingBetween(1.0);
        run(paragraph, value, size, bold);
    }

    private static void itemsTable(XWPFDocument document, TransferAct act) {
        XWPFTable table = document.createTable(1, COLUMNS.length);
        configureTable(table, true);
        XWPFTableRow header = table.getRow(0);
        header.setHeight(1260);
        header.setHeightRule(TableRowHeightRule.EXACT);
        header.setRepeatHeader(true);
        header.setCantSplitRow(true);
        for (int index = 0; index < HEADERS.length; index++) {
            setCell(header.getCell(index), HEADERS[index], 12, true,
                    index == 0 ? ParagraphAlignment.CENTER : ParagraphAlignment.LEFT, COLUMNS[index]);
        }
        String previousDesignation = null;
        int groupStart = 1;
        for (int index = 0; index < act.getItems().size(); index++) {
            TransferActItem item = act.getItems().get(index);
            BigDecimal total = item.getProjectItemAllocation() == null
                    ? item.getTotalSameCatalogItem()
                    : totalForConfigurationItem(act, item);
            String designation = value(item.getSourceDesignation());
            boolean firstOfDesignation = previousDesignation == null || !previousDesignation.equalsIgnoreCase(designation);
            if (firstOfDesignation && index > 0) {
                mergeVertically(table, 4, groupStart, index);
                groupStart = index + 1;
            }
            String[] values = {
                    String.valueOf(index + 1),
                    designation,
                    value(item.getAppliesFor()),
                    item.getQuantity().stripTrailingZeros().toPlainString(),
                    firstOfDesignation ? total.stripTrailingZeros().toPlainString() : "",
                    value(item.getShopNumber())};
            XWPFTableRow row = table.createRow();
            row.setHeight(315);
            row.setHeightRule(TableRowHeightRule.AT_LEAST);
            row.setCantSplitRow(true);
            for (int column = 0; column < values.length; column++) {
                ParagraphAlignment alignment = column == 0 || column == 3 || column == 4
                        ? ParagraphAlignment.RIGHT
                        : ParagraphAlignment.LEFT;
                setCell(row.getCell(column), values[column], 12, false, alignment, COLUMNS[column]);
            }
            previousDesignation = designation;
        }
        if (!act.getItems().isEmpty()) {
            mergeVertically(table, 4, groupStart, act.getItems().size());
        }
    }

    private static void mergeVertically(XWPFTable table, int column, int firstRow, int lastRow) {
        if (firstRow >= lastRow) {
            return;
        }
        for (int row = firstRow; row <= lastRow; row++) {
            var properties = table.getRow(row).getCell(column).getCTTc().isSetTcPr()
                    ? table.getRow(row).getCell(column).getCTTc().getTcPr()
                    : table.getRow(row).getCell(column).getCTTc().addNewTcPr();
            properties.addNewVMerge().setVal(row == firstRow ? STMerge.RESTART : STMerge.CONTINUE);
        }
    }

    private static void signatures(XWPFDocument document, TransferAct act, String sender, String receiver) {
        paragraph(document, "", 1, false, ParagraphAlignment.LEFT, 0, 220);
        XWPFTable table = document.createTable(4, 2);
        configureTable(table, false, SIGNATURE_TABLE_WIDTH);
        String[][] values = {
                {sender, receiver},
                {"Сдал _______________", "Принял _______________"},
                {value(act.getDeliveredBy()), value(act.getReceivedBy())},
                {"дата: " + DATE.format(act.getDeliveredDate()), "дата: " + DATE.format(act.getReceivedDate())}};
        int[] sizes = {14, 14, 12, 14};
        for (int row = 0; row < values.length; row++) {
            table.getRow(row).setCantSplitRow(true);
            setCell(table.getRow(row).getCell(0), values[row][0], sizes[row], false, ParagraphAlignment.LEFT, 6380);
            setCell(table.getRow(row).getCell(1), values[row][1], sizes[row], false, ParagraphAlignment.LEFT, 3600);
        }
        table.getRow(0).setHeight(570);
        table.getRow(0).setHeightRule(TableRowHeightRule.EXACT);
    }

    private static void configureTable(XWPFTable table, boolean borders) {
        configureTable(table, borders, TABLE_WIDTH);
    }

    private static void configureTable(XWPFTable table, boolean borders, int width) {
        table.setWidth(width);
        table.setWidthType(TableWidthType.DXA);
        table.setTableAlignment(TableRowAlign.LEFT);
        table.setCellMargins(0, borders ? 100 : 0, 0, borders ? 100 : 0);
        if (!borders) {
            table.removeBorders();
            return;
        }
        table.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
        table.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
        table.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
        table.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
        table.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
        table.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
    }

    private static void setCell(
            XWPFTableCell cell,
            String value,
            int size,
            boolean bold,
            ParagraphAlignment alignment,
            int width) {
        cell.setWidth(String.valueOf(width));
        cell.setWidthType(TableWidthType.DXA);
        cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
        while (!cell.getParagraphs().isEmpty()) {
            cell.removeParagraph(0);
        }
        XWPFParagraph paragraph = cell.addParagraph();
        paragraph.setAlignment(alignment);
        paragraph.setSpacingAfter(0);
        paragraph.setSpacingBefore(0);
        paragraph.setSpacingBetween(1.0);
        String[] lines = value.split("\\n", -1);
        for (int index = 0; index < lines.length; index++) {
            XWPFRun text = run(paragraph, lines[index], size, bold);
            if (index + 1 < lines.length) {
                text.addBreak();
            }
        }
    }

    private static XWPFRun run(XWPFParagraph paragraph, String value, int size, boolean bold) {
        XWPFRun run = paragraph.createRun();
        run.setFontFamily("Times New Roman");
        run.setFontSize(size);
        run.setBold(bold);
        run.setText(value);
        return run;
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    private static String organizationName(TransferAct act) {
        if (act.getManufacturerOrganization() == null) {
            return System.getProperty("engflow.act.receiver", "ООО «Вакуумная керамика»");
        }
        String shortName = act.getManufacturerOrganization().getShortName();
        return shortName == null || shortName.isBlank() ? act.getManufacturerOrganization().getName() : shortName;
    }

    private static BigDecimal totalForConfigurationItem(TransferAct act, TransferActItem item) {
        if (item.getTotalSameCatalogItem() != null) {
            return item.getTotalSameCatalogItem();
        }
        Long catalogId = item.getProjectItemAllocation().getProjectItem().getCatalogItem().getId();
        return act.getItems().stream().filter(other -> other.getProjectItemAllocation() != null)
                .filter(other -> java.util.Objects.equals(catalogId,
                        other.getProjectItemAllocation().getProjectItem().getCatalogItem().getId()))
                .map(TransferActItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
