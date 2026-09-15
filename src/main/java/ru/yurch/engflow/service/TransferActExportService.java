package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

@Service
public class TransferActExportService {

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final List<Path> FONT_PATHS = List.of(
            Path.of("C:/Windows/Fonts/times.ttf"),
            Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
            Path.of("/usr/share/fonts/truetype/liberation2/LiberationSans-Regular.ttf"));

    public byte[] docx(TransferAct act) {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            title(document, "Акт приема передачи № " + act.getDisplayNumber());
            paragraph(document, "Для передачи изделий в цех", ParagraphAlignment.CENTER);
            paragraph(document, "Дата сдачи: " + DATE_FORMAT.format(act.getDeliveredDate()), ParagraphAlignment.LEFT);
            paragraph(document, "Дата принятия: " + DATE_FORMAT.format(act.getReceivedDate()), ParagraphAlignment.LEFT);
            table(document, act);
            paragraph(document, "Сдал: " + act.getDeliveredBy() + " ____________________", ParagraphAlignment.LEFT);
            paragraph(document, "Принял: " + act.getReceivedBy() + " ____________________", ParagraphAlignment.LEFT);
            if (act.getNotes() != null && !act.getNotes().isBlank()) {
                paragraph(document, "Примечание: " + act.getNotes(), ParagraphAlignment.LEFT);
            }
            document.write(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось сформировать DOCX акта", exception);
        }
    }

    public byte[] pdf(TransferAct act) {
        return TransferActPdfRenderer.render(act);
    }

    private void title(XWPFDocument document, String value) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setAlignment(ParagraphAlignment.CENTER);
        XWPFRun run = paragraph.createRun();
        run.setBold(true);
        run.setFontFamily("Times New Roman");
        run.setFontSize(14);
        run.setText(value);
    }

    private void paragraph(XWPFDocument document, String value, ParagraphAlignment alignment) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setAlignment(alignment);
        XWPFRun run = paragraph.createRun();
        run.setFontFamily("Times New Roman");
        run.setText(value);
    }

    private void table(XWPFDocument document, TransferAct act) {
        XWPFTable table = document.createTable();
        String[] headers = {"№", "Обозначение", "Наименование", "Куда передается", "Количество", "Ед."};
        while (table.getRow(0).getTableCells().size() < headers.length) {
            table.getRow(0).addNewTableCell();
        }
        for (int index = 0; index < headers.length; index++) {
            cell(table.getRow(0).getCell(index), headers[index]);
        }
        for (int index = 0; index < act.getItems().size(); index++) {
            TransferActItem line = act.getItems().get(index);
            var item = line.getProjectItemAllocation().getProjectItem().getCatalogItem();
            XWPFTableCell[] cells = table.createRow().getTableCells().toArray(XWPFTableCell[]::new);
            cell(cells[0], String.valueOf(index + 1));
            cell(cells[1], value(item.getDesignation()));
            cell(cells[2], value(item.getName()));
            cell(cells[3], value(line.getDestinationDesignation()));
            cell(cells[4], line.getQuantity().stripTrailingZeros().toPlainString());
            cell(cells[5], item.getUnit());
        }
    }

    private void cell(XWPFTableCell cell, String value) {
        XWPFRun run = cell.getParagraphArray(0).createRun();
        run.setFontFamily("Times New Roman");
        run.setText(value);
    }

    private PDFont loadFont(PDDocument document) throws IOException {
        for (Path path : FONT_PATHS) {
            if (Files.isRegularFile(path)) {
                try (InputStream input = Files.newInputStream(path)) {
                    return PDType0Font.load(document, input);
                }
            }
        }
        throw new IllegalStateException("Не найден системный шрифт с поддержкой кириллицы для PDF");
    }

    private float text(PDPageContentStream content, PDFont font, float size, float x, float y, String value) throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(x, y);
        content.showText(value);
        content.endText();
        return y - size - 5;
    }

    private String shorten(String value, int maximum) {
        return value.length() <= maximum ? value : value.substring(0, maximum - 1) + "…";
    }

    private String value(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }
}
