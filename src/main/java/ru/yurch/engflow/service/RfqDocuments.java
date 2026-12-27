package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.web.util.HtmlUtils;

public final class RfqDocuments {

    public static final List<String> VARIABLES = List.of("greeting", "contactName", "supplierName", "projectDesignation",
            "contractNumber", "items", "userName", "signature", "date");
    public static final Map<String, String> DESCRIPTIONS = Map.of(
            "greeting", "Приветствие для получателя", "contactName", "Имя контактного лица",
            "supplierName", "Организация получателя", "projectDesignation", "Обозначения выбранных проектов",
            "contractNumber", "Номера договоров выбранных позиций", "items", "Перечень изделий и количеств",
            "userName", "Имя автора запроса", "signature", "Персональная подпись автора", "date", "Дата подготовки запроса");
    public static final String MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{([^{}]*)}}");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@,;<>]+@[^\\s@,;<>.]+(?:\\.[^\\s@,;<>.]+)+");
    private static final List<String> COLUMNS = List.of("№", "Обозначение", "Наименование", "Количество");
    private static final String CELL = "border:1px solid #bac1c8;padding:5px 8px;text-align:left";

    private RfqDocuments() {
    }

    public record Row(long catalogId, String designation, String name, String unit, BigDecimal quantity) {

        String display() {
            return quantityText(quantity) + " " + unit;
        }
    }

    public static String quantityText(BigDecimal quantity) {
        return quantity.stripTrailingZeros().toPlainString().replace('.', ',');
    }

    public record Recipient(String email, String name, Long contactId, Long organizationId, String supplier) {

        public Recipient {
            email = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
            name = clean(name);
            supplier = clean(supplier);
            if (email.length() > 254 || !EMAIL.matcher(email).matches() || name.length() > 255) {
                throw new IllegalArgumentException("Проверьте электронный адрес и имя получателя");
            }
        }
    }

    public record Context(String project, String contract, String user, String signature, LocalDate date) {
    }

    public record Letter(String subject, String plain, String html) {
    }

    static String clean(String s) {
        return s == null ? "" : s.strip();
    }

    public static List<Recipient> recipients(List<Recipient> entries, String pasted) {
        Map<String, Recipient> unique = new LinkedHashMap<>();
        for (var e : entries) {
            unique.putIfAbsent(e.email(), e);
        }
        for (var address : clean(pasted).split("[,;\\r\\n]+")) {
            if (!address.isBlank()) {
                var r = new Recipient(address, "", null, null, "");
                unique.putIfAbsent(r.email(), r);
            }
        }
        return List.copyOf(unique.values());
    }

    public static List<Row> aggregate(List<Row> rows) {
        var result = new LinkedHashMap<Long, Row>();
        for (var row : rows) {
            result.merge(row.catalogId(), row,
                    (a, b) -> new Row(a.catalogId(), a.designation(), a.name(), a.unit(), a.quantity().add(b.quantity())));
        }
        return List.copyOf(result.values());
    }

    private static String html(String s) {
        return HtmlUtils.htmlEscape(clean(s)).replace("\r\n", "\n").replace("\n", "<br>");
    }

    private static List<String> columns(boolean numbered) {
        return numbered ? COLUMNS : COLUMNS.subList(1, COLUMNS.size());
    }

    private static String table(List<Row> rows, boolean rich, boolean numbered) {
        var result = new StringBuilder();
        if (rich) {
            result.append("<table style=\"border-collapse:collapse;font:14px Arial,sans-serif\"><thead><tr>");
            columns(numbered)
                    .forEach(c -> result.append("<th style=\"background:#eef1f4;").append(CELL).append("\">").append(c).append("</th>"));
            result.append("</tr></thead><tbody>");
        } else {
            result.append(String.join("\t", columns(numbered)));
        }
        for (int i = 0; i < rows.size(); i++) {
            var r = rows.get(i);
            var cells = numbered
                    ? List.of(Integer.toString(i + 1), clean(r.designation()), r.name(), r.display())
                    : List.of(clean(r.designation()), r.name(), r.display());
            if (rich) {
                result.append("<tr>");
                cells.forEach(c -> result.append("<td style=\"").append(CELL).append("\">").append(html(c)).append("</td>"));
                result.append("</tr>");
            } else {
                result.append('\n').append(String.join("\t", cells));
            }
        }
        return rich ? result.append("</tbody></table>").toString() : result.toString();
    }

    public static void validate(String subject, String body) {
        if (clean(subject).isEmpty() || subject.length() > 512 || subject.matches("(?s).*[\\r\\n].*")
                || clean(body).isEmpty() || body.length() > 50000) {
            throw new IllegalArgumentException("Проверьте тему и текст письма");
        }
        for (var source : List.of(subject, body)) {
            var m = VARIABLE.matcher(source);
            while (m.find()) {
                if (!VARIABLES.contains(m.group(1))) {
                    throw new IllegalArgumentException("Неизвестная переменная: " + m.group());
                }
            }
            String remaining = VARIABLE.matcher(source).replaceAll("");
            if (remaining.contains("{{") || remaining.contains("}}")) {
                throw new IllegalArgumentException("Неверная запись переменной шаблона");
            }
        }
        if (subject.contains("{{items}}") || subject.contains("{{signature}}")) {
            throw new IllegalArgumentException("Таблица и подпись допустимы только в тексте письма");
        }
    }

    public static Letter render(String subject, String body, String format, Recipient r, Context c, List<Row> rows) {
        return render(subject, body, format, r, c, rows, true);
    }

    public static Letter render(String subject, String body, String format, Recipient r, Context c, List<Row> rows, boolean numbered) {
        return render(subject, body, format, r.name(), r.supplier(), c, rows, numbered);
    }

    static Map<String, String> values(String name, String supplier, Context c) {
        return Map.of("greeting", clean(name).isEmpty() ? "Добрый день!" : "Добрый день, " + name + "!",
                "contactName", clean(name), "supplierName", clean(supplier), "projectDesignation", clean(c.project()),
                "contractNumber", clean(c.contract()), "userName", clean(c.user()), "signature", clean(c.signature()),
                "date", c.date().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")));
    }

    public static Map<String, String> hints(String name, String supplier, Context c, List<Row> rows) {
        return hints(name, supplier, c, rows, true);
    }

    public static Map<String, String> hints(String name, String supplier, Context c, List<Row> rows, boolean numbered) {
        var result = new LinkedHashMap<>(values(name, supplier, c));
        var items = new StringJoiner("\n");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            items.add((numbered ? (i + 1) + ". " : "") + clean(row.designation()) + " " + row.name() + ": " + row.display());
        }
        result.put("items", items.toString());
        return result;
    }

    static Letter render(String subject, String body, String format, String name, String supplier, Context c, List<Row> rows) {
        return render(subject, body, format, name, supplier, c, rows, true);
    }

    static Letter render(
            String subject,
            String body,
            String format,
            String name,
            String supplier,
            Context c,
            List<Row> rows,
            boolean numbered) {
        validate(subject, body);
        if (!Set.of("HTML", "XLSX").contains(format)) {
            throw new IllegalArgumentException("Неверный формат");
        }
        var vars = values(name, supplier, c);
        if (format.equals("HTML") && !body.contains("{{items}}")) {
            body += "\n\n{{items}}";
        }
        String textTable = body.contains("{{items}}") ? table(rows, false, numbered) : "";
        String richTable = body.contains("{{items}}") ? table(rows, true, numbered) : "";
        String title = expand(subject, vars, "", false);
        if (title.isBlank() || title.length() > 512 || title.contains("\n") || title.contains("\r")) {
            throw new IllegalArgumentException("Проверьте сформированную тему");
        }
        return new Letter(title, expand(body, vars, textTable, false), expand(body, vars, richTable, true));
    }

    private static String expand(String source, Map<String, String> vars, String items, boolean rich) {
        Matcher m = VARIABLE.matcher(source);
        int start = 0;
        var out = new StringBuilder();
        while (m.find()) {
            String literal = source.substring(start, m.start());
            out.append(rich ? escapeLiteral(literal) : literal);
            if (m.group(1).equals("items")) {
                out.append(items);
            } else {
                String value = vars.get(m.group(1));
                out.append(rich ? html(value) : value);
            }
            start = m.end();
        }
        String tail = source.substring(start);
        return out.append(rich ? escapeLiteral(tail) : tail).toString();
    }

    private static String escapeLiteral(String s) {
        return HtmlUtils.htmlEscape(s).replace("\r\n", "\n").replace("\n", "<br>");
    }

    public static byte[] workbook(List<Row> rows) {
        return workbook(rows, true);
    }

    public static byte[] workbook(List<Row> rows, boolean numbered) {
        try (var book = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Перечень");
            var header = book.createCellStyle();
            var font = book.createFont();
            font.setBold(true);
            header.setFont(font);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setBorderBottom(BorderStyle.THIN);
            var first = sheet.createRow(0);
            var headers = columns(numbered);
            for (int i = 0; i < headers.size(); i++) {
                var cell = first.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(header);
            }
            Map<String, CellStyle> types = new LinkedHashMap<>();
            int offset = numbered ? 1 : 0;
            for (int i = 0; i < rows.size(); i++) {
                var item = rows.get(i);
                var row = sheet.createRow(i + 1);
                if (numbered) {
                    row.createCell(0).setCellValue(i + 1);
                }
                row.createCell(offset).setCellValue(clean(item.designation()));
                row.createCell(offset + 1).setCellValue(item.name());
                var q = row.createCell(offset + 2);
                q.setCellValue(item.quantity().doubleValue());
                String mask = (item.quantity().stripTrailingZeros().scale() > 0 ? "0.####" : "0") + " \"" + item.unit().replace("\"", "")
                        + "\"";
                q.setCellStyle(types.computeIfAbsent(mask, k -> {
                    var style = book.createCellStyle();
                    style.setDataFormat(book.createDataFormat().getFormat(k));
                    return style;
                }));
            }
            if (numbered) {
                sheet.setColumnWidth(0, 8 * 256);
            }
            sheet.setColumnWidth(offset, 26 * 256);
            sheet.setColumnWidth(offset + 1, 56 * 256);
            sheet.setColumnWidth(offset + 2, 20 * 256);
            sheet.createFreezePane(0, 1);
            book.write(bytes);
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось сформировать Excel", e);
        }
    }
}
