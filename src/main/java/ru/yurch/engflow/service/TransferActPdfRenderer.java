package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

/**
 * Page geometry and table columns follow the supplied transfer act template.
 */
final class TransferActPdfRenderer {

    private static final float LEFT = 70.9f;
    private static final float TOP = 777.9f;
    private static final float WIDTH = 490f;
    private static final float BOTTOM = 35f;
    private static final float[] COLUMNS = {24.9f, 109.55f, 112.85f, 74.95f, 82.6f, 85.15f};
    private static final String[] HEADERS = {
            "№",
            "Обозначение\nзаготовки",
            "Применяется для",
            "Количество",
            "Общее кол-\nво заготовок\nодного\nтипоразмера",
            "Номер\nзаказа/\nНомер\nцеховой"};
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final PDDocument document;
    private final PDFont regular;
    private final PDFont bold;
    private PDPageContentStream stream;
    private float y;

    private TransferActPdfRenderer(PDDocument document) throws IOException {
        this.document = document;
        regular = font(document, "engflow.pdf.font", "C:/Windows/Fonts/times.ttf");
        bold = font(document, "engflow.pdf.bold-font", "C:/Windows/Fonts/timesbd.ttf");
    }

    static byte[] render(TransferAct act) {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            TransferActPdfRenderer renderer = new TransferActPdfRenderer(document);
            try {
                renderer.draw(act);
            } finally {
                if (renderer.stream != null) {
                    renderer.stream.close();
                }
            }
            document.save(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось сформировать PDF акта", exception);
        }
    }

    private void draw(TransferAct act) throws IOException {
        newPage();
        String title = "Акт приема-передачи изделий №" + act.getDisplayNumber();
        for (String line : wrap(title, bold, 14, WIDTH)) {
            text(line, bold, 14, LEFT + (WIDTH - width(line, bold, 14)) / 2, y - 14);
            y -= 17;
        }
        y -= 10;
        // Organizations are configurable; defaults reproduce the supplied template.
        String sender = System.getProperty("engflow.act.sender", "ООО «ИОНТЕК-нано»");
        String receiver = organizationName(act);
        List<String> intro = wrap(sender + " передает " + receiver + " следующие позиции:", regular, 14, WIDTH - 35.45f);
        for (int index = 0; index < intro.size(); index++) {
            text(intro.get(index), regular, 14, LEFT + (index == 0 ? 35.45f : 0), y - 14);
            y -= 18;
        }
        y -= 13;
        row(HEADERS, bold, true);
        String previousDesignation = null;
        for (int index = 0; index < act.getItems().size(); index++) {
            TransferActItem item = act.getItems().get(index);
            BigDecimal total = item.getProjectItemAllocation() == null
                    ? item.getTotalSameCatalogItem()
                    : totalForConfigurationItem(act, item);
            String designation = value(item.getSourceDesignation());
            boolean firstOfDesignation = previousDesignation == null || !previousDesignation.equalsIgnoreCase(designation);
            row(new String[]{
                    String.valueOf(index + 1),
                    designation,
                    value(item.getAppliesFor()),
                    item.getQuantity().stripTrailingZeros().toPlainString(),
                    firstOfDesignation ? total.stripTrailingZeros().toPlainString() : "",
                    value(item.getShopNumber())}, regular, false);
            previousDesignation = designation;
        }
        signatures(act, sender, receiver);
    }

    private void row(String[] values, PDFont font, boolean header) throws IOException {
        List<List<String>> cells = new ArrayList<>();
        int count = 1;
        for (int col = 0; col < values.length; col++) {
            List<String> lines = wrap(values[col], font, 12, COLUMNS[col] - 10);
            cells.add(lines);
            count = Math.max(count, lines.size());
        }
        int offset = 0;
        while (offset < count) {
            if (y - 22 < BOTTOM) {
                newPage();
                if (!header) {
                    row(HEADERS, bold, true);
                }
            }
            int capacity = Math.max(1, (int) ((y - BOTTOM - 8) / 14));
            int shown = Math.min(count - offset, capacity);
            float height = shown * 14 + (header ? 8 : 1.75f);
            float x = LEFT;
            stream.setLineWidth(0.5f);
            for (int col = 0; col < values.length; col++) {
                stream.addRect(x, y - height, COLUMNS[col], height);
                stream.stroke();
                for (int line = 0; line < shown && offset + line < cells.get(col).size(); line++) {
                    String value = cells.get(col).get(offset + line);
                    float textX = x + 5;
                    if (header && col == 0) {
                        textX = x + (COLUMNS[col] - width(value, font, 12)) / 2;
                    } else if (!header && (col == 0 || col == 3 || col == 4)) {
                        textX = x + COLUMNS[col] - 5 - width(value, font, 12);
                    }
                    float inset = header ? (height - cells.get(col).size() * 14) / 2 + 11 : 12;
                    text(value, font, 12, textX, y - inset - line * 14);
                }
                x += COLUMNS[col];
            }
            y -= height;
            offset += shown;
        }
    }

    private void signatures(TransferAct act, String sender, String receiver) throws IOException {
        float columnWidth = 180;
        List<String> left = wrap(sender, regular, 14, columnWidth);
        List<String> right = wrap(receiver, regular, 14, columnWidth);
        List<String> delivered = wrap(value(act.getDeliveredBy()), regular, 12, columnWidth);
        List<String> received = wrap(value(act.getReceivedBy()), regular, 12, columnWidth);
        int orgLines = Math.max(left.size(), right.size());
        int nameLines = Math.max(delivered.size(), received.size());
        float height = 42 + orgLines * 16 + 22 + nameLines * 14 + 22;
        if (y - height < BOTTOM) {
            newPage();
        }
        y -= 42;
        columns(left, right, 14, 16);
        y -= orgLines * 16 + 8;
        text("Сдал _______________", regular, 14, LEFT, y);
        text("Принял _______________", regular, 14, LEFT + 319, y);
        y -= 17;
        columns(delivered, received, 12, 14);
        y -= nameLines * 14 + 4;
        text("дата: " + DATE.format(act.getDeliveredDate()), regular, 14, LEFT, y);
        text("дата: " + DATE.format(act.getReceivedDate()), regular, 14, LEFT + 319, y);
    }

    private void columns(List<String> left, List<String> right, float size, float leading) throws IOException {
        for (int index = 0; index < left.size(); index++) {
            text(left.get(index), regular, size, LEFT, y - index * leading);
        }
        for (int index = 0; index < right.size(); index++) {
            text(right.get(index), regular, size, LEFT + 319, y - index * leading);
        }
    }

    private void newPage() throws IOException {
        if (stream != null) {
            stream.close();
        }
        PDPage page = new PDPage(new PDRectangle(612.1f, 792.1f));
        document.addPage(page);
        stream = new PDPageContentStream(document, page);
        y = TOP;
    }

    private static PDFont font(PDDocument document, String property, String defaultPath) throws IOException {
        Path path = Path.of(System.getProperty(property, defaultPath));
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("Укажите путь к Times New Roman через -D" + property + "=<font.ttf>");
        }
        return PDType0Font.load(document, path.toFile());
    }

    private void text(String value, PDFont font, float size, float x, float baseline) throws IOException {
        stream.beginText();
        stream.setFont(font, size);
        stream.newLineAtOffset(x, baseline);
        stream.showText(value);
        stream.endText();
    }

    private static float width(String value, PDFont font, float size) throws IOException {
        return font.getStringWidth(value) * size / 1000;
    }

    private static List<String> wrap(String value, PDFont font, float size, float maximum) throws IOException {
        List<String> result = new ArrayList<>();
        for (String paragraph : value.replace("\r", "").replace("\t", " ").split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split(" +")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (width(candidate, font, size) <= maximum) {
                    line.setLength(0);
                    line.append(candidate);
                } else {
                    if (!line.isEmpty()) {
                        result.add(line.toString());
                        line.setLength(0);
                    }
                    for (char character : word.toCharArray()) {
                        if (width(line.toString() + character, font, size) > maximum && !line.isEmpty()) {
                            result.add(line.toString());
                            line.setLength(0);
                        }
                        line.append(character);
                    }
                }
            }
            result.add(line.toString());
        }
        return result;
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
