package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;
import org.springframework.stereotype.Component;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Reads only the agreed catalog sheet. Formula values are read from the saved
 * cache, not recalculated.
 */
@Component
public final class CatalogImportExcel {

    public static final String SHEET = "Перечень позиций";
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final int MAX_ROWS = 10_000;
    public static final int MAX_COLUMNS = 128;
    private static final long MAX_EXPANDED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_CELLS = 250_000;
    private static final int MAX_TEXT = 8_000_000;
    private static final int MAX_CELL_TEXT = 4096;
    private static final int HEADER_SCAN = 50;
    private static final Pattern SPACE = Pattern.compile("[\\p{Z}\\s]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern QUANTITY = Pattern.compile("(?iu)^([+-]?\\d+(?:[.,]\\d+)?)\\s*([\\p{L}][\\p{L}\\p{N}./-]*)?$");
    private static final Pattern MATERIAL = Pattern.compile(
            "(?iuU)\\b(кабель(?:-канал)?|провод|трубк[аиу]|труб[аыу]|шланг|профил[ьея]|лент[аыу]|шнур|рукав)\\b");
    private static final Pattern PACKAGE = Pattern.compile("(?iuU)\\b(бухт\\p{L}*|рулон\\p{L}*|упаковк\\p{L}*|моток|отрезок)\\b");
    private static final String UNKNOWN_QUANTITY = "Требуется уточнение (нет результата формулы)";
    private static final Set<String> DESIGNATION = Set.of("обозначение", "обозначение изделия", "артикул", "артикул изделия",
            "код изделия", "part number", "part no", "designation");
    private static final Set<String> NAME = Set.of("наименование", "наименование изделия", "наименование позиции", "название",
            "название изделия", "name", "description", "item name");
    private static final Set<String> COUNT = Set.of("количество", "кол-во", "кол.", "кол", "qty", "quantity");
    private static final Set<String> SUPPLIER = Set.of("поставщик", "поставщики", "организация-поставщик", "supplier", "suppliers",
            "название поставщика", "наименование поставщика");

    /**
     * Excel uses one-based row and column numbers; header row zero means data
     * starts on row 1.
     */
    public record Mapping(int headerRow, int designation, int name, Integer quantity, Integer supplier) {
    }

    public record SourceRow(String fileName, int rowNumber, String designation, String name, String quantity, String supplier) {
    }

    public record Column(int index, String letter, String header, List<String> samples) {
    }

    public record Inspection(String fileName, String sheetName, int rowCount, List<Column> columns, Mapping mapping,
            List<String> warnings, String signature) {
    }

    public record SupplierParts(List<String> names, boolean ambiguous, String warning) {
    }

    public record UnitHint(String unit, boolean review, String warning) {
    }

    private record Value(String text, String quantity, boolean unresolved) {

        private static final Value EMPTY = new Value("", "", false);
        private static final Value INVALID = new Value("", "", true);

        boolean meaningful() {
            return unresolved || !display(text).isEmpty();
        }
    }

    private static final class Table {

        private final Map<Integer, Map<Integer, Value>> rows = new TreeMap<>();
        private int columns;
        private int cells;
        private int characters;
        private int unresolved;

        private void add(int row, int column, Value value) {
            if (!value.meaningful()) {
                return;
            }
            if (row < 1 || row > MAX_ROWS || column < 1 || column > MAX_COLUMNS) {
                throw problem("Лист содержит данные за пределами допустимых " + MAX_ROWS + " строк или " + MAX_COLUMNS + " столбцов");
            }
            cells++;
            characters += value.text().length() + value.quantity().length();
            if (cells > MAX_CELLS || characters > MAX_TEXT || value.text().length() > MAX_CELL_TEXT
                    || value.quantity().length() > MAX_CELL_TEXT) {
                throw problem("Слишком большой объём данных на листе");
            }
            rows.computeIfAbsent(row, r -> new TreeMap<>()).put(column, value);
            columns = Math.max(columns, column);
            if (value.unresolved()) {
                unresolved++;
            }
        }

        private Value value(int row, Integer column) {
            if (column == null) {
                return Value.EMPTY;
            }
            return rows.getOrDefault(row, Map.of()).getOrDefault(column, Value.EMPTY);
        }
    }

    public Inspection inspect(byte[] bytes, String fileName) {
        String name = fileName(fileName);
        Table table = table(bytes, name);
        var detected = detect(table);
        Mapping mapping = detected.mapping();
        int header = detected.header();
        List<String> warnings = new ArrayList<>();
        if (mapping == null) {
            warnings.add("Не удалось однозначно определить заголовки. Укажите строку заголовков и столбцы вручную.");
        } else if (detected.ambiguousOptional()) {
            warnings.add("Некоторые необязательные столбцы неоднозначны; проверьте сопоставление количества и поставщика.");
        }
        if (table.unresolved > 0) {
            warnings.add("Ячейки без пригодного сохранённого результата: " + table.unresolved
                    + ". При необходимости пересчитайте и сохраните файл в Excel.");
        }
        List<Column> columns = new ArrayList<>();
        for (int col = 1; col <= table.columns; col++) {
            List<String> samples = new ArrayList<>();
            for (int row : table.rows.keySet()) {
                if (row <= header) {
                    continue;
                }
                Value value = table.value(row, col);
                if (value.meaningful()) {
                    String sample = value.unresolved() ? "Нет результата" : display(value.text());
                    samples.add(sample.length() > 150 ? sample.substring(0, 149) + "…" : sample);
                    if (samples.size() == 3) {
                        break;
                    }
                }
            }
            columns.add(new Column(col, CellReference.convertNumToColString(col - 1), display(table.value(header, col).text()),
                    List.copyOf(samples)));
        }
        int count = mapping == null
                ? (int) table.rows.keySet().stream().filter(r -> r > header).count()
                : (int) table.rows.keySet().stream().filter(r -> selected(table, r, mapping)).count();
        return new Inspection(name, SHEET, count, List.copyOf(columns), mapping, List.copyOf(warnings), signature(table, header));
    }

    public List<SourceRow> read(byte[] bytes, String fileName, Mapping mapping) {
        String name = fileName(fileName);
        Table table = table(bytes, name);
        validateMapping(mapping, table);
        List<SourceRow> rows = new ArrayList<>();
        for (int row : table.rows.keySet()) {
            if (!selected(table, row, mapping)) {
                continue;
            }
            String designation = required(table.value(row, mapping.designation()), name, row, "Обозначение");
            String itemName = required(table.value(row, mapping.name()), name, row, "Наименование");
            Value supplier = table.value(row, mapping.supplier());
            if (supplier.unresolved()) {
                throw problem(name + ", строка " + row
                        + ": у поставщика нет пригодного результата. Пересчитайте файл или исправьте ячейку.");
            }
            Value qty = table.value(row, mapping.quantity());
            rows.add(new SourceRow(name, row, display(designation), display(itemName),
                    qty.unresolved() ? UNKNOWN_QUANTITY : display(qty.quantity()), supplierText(supplier.text())));
        }
        return List.copyOf(rows);
    }

    private static String required(Value value, String fileName, int row, String column) {
        if (value.unresolved()) {
            throw problem(fileName + ", строка " + row + " («" + column
                    + "»): нет пригодного сохранённого значения. Пересчитайте файл или исправьте ячейку.");
        }
        return value.text();
    }

    private static boolean selected(Table table, int row, Mapping mapping) {
        if (row <= mapping.headerRow()) {
            return false;
        }
        Value designation = table.value(row, mapping.designation());
        Value name = table.value(row, mapping.name());
        if (!designation.meaningful() && !name.meaningful()) {
            return false;
        }
        // Some exported lists repeat the same column headers between sections.
        return mapping.headerRow() == 0 || !DESIGNATION.contains(header(designation.text())) || !NAME.contains(header(name.text()));
    }

    private static void validateMapping(Mapping m, Table table) {
        if (m == null || m.headerRow() < 0 || m.headerRow() > MAX_ROWS || m.designation() < 1 || m.name() < 1) {
            throw problem("Укажите строку заголовков, обозначение и наименование");
        }
        var used = new HashSet<Integer>();
        for (Integer column : new Integer[]{m.designation(), m.name(), m.quantity(), m.supplier()}) {
            if (column != null && (column < 1 || column > table.columns || !used.add(column))) {
                throw problem("Выберите разные существующие столбцы для всех полей");
            }
        }
        if (m.headerRow() >= (table.rows.isEmpty() ? 0 : table.rows.keySet().stream().mapToInt(Integer::intValue).max().orElse(0))) {
            throw problem("После строки заголовков нет данных");
        }
    }

    private record Detection(int header, Mapping mapping, boolean ambiguousOptional) {
    }

    private static Detection detect(Table table) {
        int first = table.rows.isEmpty() ? 0 : table.rows.keySet().iterator().next();
        Detection best = new Detection(first, null, false);
        int score = -1;
        for (int row : table.rows.keySet()) {
            if (row > HEADER_SCAN) {
                break;
            }
            List<Integer> designation = new ArrayList<>();
            List<Integer> name = new ArrayList<>();
            List<Integer> quantity = new ArrayList<>();
            List<Integer> supplier = new ArrayList<>();
            table.rows.get(row).forEach((col, value) -> {
                String h = header(value.text());
                if (DESIGNATION.contains(h)) {
                    designation.add(col);
                } else if (NAME.contains(h)) {
                    name.add(col);
                } else if (COUNT.contains(h) || h.startsWith("количество,") || h.startsWith("количество (")) {
                    quantity.add(col);
                } else if (SUPPLIER.contains(h)) {
                    supplier.add(col);
                }
            });
            int candidate = (designation.isEmpty() ? 0 : 1) + (name.isEmpty() ? 0 : 1)
                    + (quantity.isEmpty() ? 0 : 1) + (supplier.isEmpty() ? 0 : 1);
            if (designation.size() == 1 && name.size() == 1) {
                if (best.mapping() == null || candidate > score) {
                    best = new Detection(row, new Mapping(row, designation.getFirst(), name.getFirst(), unique(quantity),
                            unique(supplier)), quantity.size() > 1 || supplier.size() > 1);
                    score = candidate;
                }
            } else if (best.mapping() == null && candidate > score) {
                best = new Detection(row, null, false);
                score = candidate;
            }
        }
        return best;
    }

    private static String header(String value) {
        return normalize(value).replaceFirst("[:：]$", "").strip();
    }

    private static Integer unique(List<Integer> cols) {
        return cols.size() == 1 ? cols.getFirst() : null;
    }

    private static String signature(Table table, int row) {
        StringBuilder text = new StringBuilder(SHEET).append('|').append(row);
        table.rows.getOrDefault(row, Map.of()).forEach((col, val) -> {
            String h = header(val.text());
            text.append('|').append(col).append(':').append(h.length()).append(':').append(h);
        });
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static String display(String value) {
        return value == null ? "" : SPACE.matcher(value).replaceAll(" ").trim();
    }

    public static String normalize(String value) {
        return display(value).toLowerCase(Locale.ROOT);
    }

    private static String supplierText(String value) {
        StringBuilder result = new StringBuilder();
        for (String line : value.split("\\R", -1)) {
            String clean = display(line);
            if (!clean.isEmpty()) {
                if (!result.isEmpty()) {
                    result.append('\n');
                }
                result.append(clean);
            }
        }
        return result.toString();
    }

    public static SupplierParts suppliers(String value) {
        var names = new LinkedHashMap<String, String>();
        String text = supplierText(value == null ? "" : value);
        StringBuilder part = new StringBuilder();
        boolean ambiguous = false;
        int depth = 0;
        char closingQuote = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (closingQuote != 0) {
                if (ch == closingQuote) {
                    closingQuote = 0;
                }
                part.append(ch);
                continue;
            }
            if (ch == '"' || ch == '«' || ch == '“') {
                closingQuote = ch == '«' ? '»' : ch == '“' ? '”' : '"';
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                if (depth == 0) {
                    ambiguous = true;
                } else {
                    depth--;
                }
            } else if (depth == 0) {
                boolean definite = ch == '\n' || ch == ';' || ch == '|';
                boolean maybe = ch == ',' || ch == '/' || ch == '\\' || ch == '+';
                boolean conjunction = ch == ' ' && i + 2 < text.length()
                        && text.regionMatches(true, i, " и ", 0, 3);
                if (definite || maybe || conjunction) {
                    remember(names, part);
                    part.setLength(0);
                    ambiguous |= maybe || conjunction;
                    if (conjunction) {
                        i += 2;
                    }
                    continue;
                }
            }
            part.append(ch);
        }
        remember(names, part);
        ambiguous |= closingQuote != 0 || depth != 0;
        return new SupplierParts(List.copyOf(names.values()), ambiguous,
                ambiguous ? "Неоднозначный список поставщиков: проверьте разделение и сопоставление." : "");
    }

    private static void remember(Map<String, String> names, StringBuilder part) {
        String name = display(part.toString());
        if (!name.isEmpty()) {
            names.putIfAbsent(normalize(name), name);
        }
    }

    public static UnitHint unitHint(String name, String quantity) {
        return unitHint(name, quantity, ignored -> null);
    }

    static UnitHint unitHint(String name, String quantity, java.util.function.Function<String, String> knownUnit) {
        String number = display(quantity);
        boolean material = MATERIAL.matcher(display(name)).find();
        boolean pack = PACKAGE.matcher(display(name)).find();
        String unit = "шт.";
        boolean fractional = false;
        if (!number.isBlank()) {
            var match = QUANTITY.matcher(number);
            if (!match.matches()) {
                return new UnitHint(unit, true, "Количество не распознано: уточните единицу измерения.");
            }
            BigDecimal qty;
            try {
                qty = new BigDecimal(match.group(1).replace(',', '.'));
                fractional = qty.stripTrailingZeros().scale() > 0;
            } catch (NumberFormatException exception) {
                return new UnitHint(unit, true, "Количество не распознано: уточните единицу измерения.");
            }
            if (match.group(2) != null) {
                String explicit = match.group(2).toLowerCase(Locale.ROOT).replace(".", "");
                String suggested = switch (explicit) {
                    case "шт" -> "шт.";
                    case "компл", "комплект" -> "компл.";
                    case "уп", "упаковка" -> "уп.";
                    case "м", "мм", "кг", "г", "л" -> explicit;
                    default -> knownUnit.apply(match.group(2));
                };
                if (suggested == null) {
                    return new UnitHint(unit, true, "Неизвестная единица в количестве: требуется уточнение.");
                }
                return new UnitHint(suggested, !"шт.".equals(suggested) || fractional,
                        "В исходном количестве указана единица " + match.group(2) + ". Проверьте ее; пересчёт не выполняется.");
            }
        }
        if (pack && (fractional || material)) {
            return new UnitHint("уп.", true, "Изделие указано в упаковке/бухте: уточните, считать упаковки или мерную длину.");
        }
        if (material) {
            return new UnitHint(fractional ? "м" : unit, true,
                    "Возможно мерное изделие: уточните единицу измерения (шт., м или мм). Исходное количество не меняется.");
        }
        if (fractional) {
            return new UnitHint(unit, true, "Дробное количество для штучной единицы: уточните единицу измерения.");
        }
        return new UnitHint(unit, false, "");
    }

    private static Table table(byte[] bytes, String fileName) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw problem("Нужен непустой Excel-файл размером до 10 МБ");
        }
        try {
            FileMagic magic = FileMagic.valueOf(bytes);
            if (fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx") && magic == FileMagic.OOXML) {
                return xlsx(bytes);
            }
            if (fileName.toLowerCase(Locale.ROOT).endsWith(".xls") && magic == FileMagic.OLE2) {
                return xls(bytes);
            }
            throw problem("Загрузите файл Excel в формате .xlsx или .xls");
        } catch (ImportProblem p) {
            throw p;
        } catch (Exception ex) {
            throw problem("Не удалось прочитать Excel-файл. Проверьте формат, защиту и целостность файла.");
        }
    }

    private static String fileName(String raw) {
        String file = raw == null ? "" : raw.replace('\\', '/');
        file = display(file.substring(file.lastIndexOf('/') + 1));
        if (file.isBlank() || file.length() > 255 || file.codePoints().anyMatch(Character::isISOControl)) {
            throw problem("Некорректное имя Excel-файла");
        }
        return file;
    }

    private static Table xlsx(byte[] bytes) throws Exception {
        Path temp = Files.createTempFile("engflow-catalog-import-", ".xlsx");
        try {
            Files.write(temp, bytes);
            // Inspect archive metadata only. POI's own zip-bomb protection remains enabled.
            try (var zip = new ZipFile(temp.toFile())) {
                long total = 0;
                Set<String> names = new HashSet<>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!names.add(entry.getName()) || names.size() > 1024 || entry.getSize() < 0
                            || entry.getSize() > MAX_EXPANDED_BYTES - total) {
                        throw problem("Слишком большой или некорректный архив Excel");
                    }
                    total += entry.getSize();
                }
            }
            try (var pack = OPCPackage.open(temp.toFile(), PackageAccess.READ)) {
                var reader = new XSSFReader(pack);
                reader.setUseReadOnlySharedStringsTable(true);
                var target = new TargetSheet();
                try (var metadata = reader.getWorkbookData()) {
                    parse(metadata, target);
                }
                if (target.id == null) {
                    throw problem("Лист «" + SHEET + "» не найден");
                }
                var table = new Table();
                var handler = new Worksheet(table, reader.getSharedStringsTable(), reader.getStylesTable());
                // Access the one worksheet by its relationship, without opening the streams of
                // other sheets.
                try (var worksheet = reader.getSheet(target.id)) {
                    parse(worksheet, handler);
                }
                return table;
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void parse(InputStream input, DefaultHandler handler) throws Exception {
        var parser = XMLHelper.newXMLReader();
        parser.setContentHandler(handler);
        parser.parse(new InputSource(input));
    }

    private static final class TargetSheet extends DefaultHandler {

        private String id;

        @Override
        public void startElement(String uri, String local, String qualified, Attributes attrs) {
            if ("sheet".equals(local) && SHEET.equals(attrs.getValue("name"))) {
                if (id != null) {
                    throw problem("Найдено несколько листов с одинаковым именем");
                }
                for (int k = 0; k < attrs.getLength(); k++) {
                    if ("id".equals(attrs.getLocalName(k))) {
                        id = attrs.getValue(k);
                        return;
                    }
                }
            }
        }
    }

    private static final class Worksheet extends DefaultHandler {

        private final Table table;
        private final SharedStrings strings;
        private final StylesTable styles;
        private int row;
        private int column;
        private String type;
        private int style;
        private boolean formula;
        private boolean cached;
        private boolean insideCell;
        private boolean inPhonetics;
        private String capture;
        private final StringBuilder data = new StringBuilder();

        Worksheet(Table table, SharedStrings strings, StylesTable styles) {
            this.table = table;
            this.strings = strings;
            this.styles = styles;
        }

        @Override
        public void startElement(String uri, String local, String qualified, Attributes attrs) {
            switch (local) {
                case "row" -> {
                    row = attrs.getValue("r") == null ? row + 1 : Integer.parseInt(attrs.getValue("r"));
                    column = 0;
                }
                case "c" -> {
                    var ref = attrs.getValue("r");
                    column = ref == null ? column + 1 : new CellReference(ref).getCol() + 1;
                    type = attrs.getValue("t");
                    style = attrs.getValue("s") == null ? 0 : Integer.parseInt(attrs.getValue("s"));
                    formula = false;
                    cached = false;
                    insideCell = true;
                    inPhonetics = false;
                    data.setLength(0);
                    capture = null;
                }
                case "f" -> {
                    if (insideCell) {
                        formula = true;
                    }
                }
                case "v" -> {
                    if (insideCell) {
                        cached = true;
                        capture = "v";
                    }
                }
                case "rPh" -> inPhonetics = true;
                case "t" -> {
                    if (insideCell && "inlineStr".equals(type) && !inPhonetics) {
                        cached = true;
                        capture = "t";
                    }
                }
                default -> {
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (capture != null) {
                if (data.length() + length > MAX_CELL_TEXT) {
                    throw problem("Слишком длинное значение в ячейке");
                }
                data.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String local, String qualified) {
            if (local.equals(capture)) {
                capture = null;
            }
            if ("rPh".equals(local)) {
                inPhonetics = false;
            }
            if ("c".equals(local) && insideCell) {
                table.add(row, column, value());
                insideCell = false;
            }
        }

        private Value value() {
            String raw = data.toString();
            if ("e".equals(type) || formula && (!cached || raw.isEmpty() && !"str".equals(type))) {
                return Value.INVALID;
            }
            if (raw.isEmpty()) {
                return Value.EMPTY;
            }
            return switch (type == null ? "n" : type) {
                case "s" -> text(strings.getItemAt(Integer.parseInt(raw)).getString());
                case "str", "inlineStr", "d" -> text(raw);
                case "b" -> text("1".equals(raw) ? "TRUE" : "FALSE");
                case "n" -> numeric(raw, styles == null || style >= styles.getNumCellStyles()
                        ? null
                        : styles.getStyleAt(style).getDataFormatString());
                default -> Value.INVALID;
            };
        }
    }

    private static Table xls(byte[] bytes) throws IOException {
        var result = new Table();
        // Binary BIFF workbook metadata is read by POI, but only the nominated sheet's
        // cells are visited.
        try (var workbook = new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = workbook.getSheet(SHEET);
            if (sheet == null || !SHEET.equals(sheet.getSheetName())) {
                throw problem("Лист «" + SHEET + "» не найден");
            }
            for (var row : sheet) {
                for (Cell cell : row) {
                    var type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
                    Value value = switch (type) {
                        case STRING -> text(cell.getStringCellValue());
                        case NUMERIC -> numeric(BigDecimal.valueOf(cell.getNumericCellValue()).toPlainString(),
                                cell.getCellStyle().getDataFormatString());
                        case BOOLEAN -> text(cell.getBooleanCellValue() ? "TRUE" : "FALSE");
                        case ERROR -> Value.INVALID;
                        default -> Value.EMPTY;
                    };
                    result.add(row.getRowNum() + 1, cell.getColumnIndex() + 1, value);
                }
            }
        }
        return result;
    }

    private static Value text(String value) {
        return new Value(value, value, false);
    }

    private static Value numeric(String raw, String format) {
        try {
            BigDecimal value = new BigDecimal(raw);
            if (Math.abs((long) value.scale()) > 100 || value.precision() > 100) {
                return Value.INVALID;
            }
            String plain = value.stripTrailingZeros().toPlainString();
            String id = plain;
            String quantity = plain;
            if (format != null && format.length() <= 128) {
                // A fixed-width numeric identifier often uses the Excel mask 000000. Other
                // numeric formats do not
                // control designation rendering (scientific notation, currency, dates and
                // decimal zero padding).
                if (format.matches("0{2,128}") && value.signum() >= 0 && value.stripTrailingZeros().scale() <= 0
                        && plain.length() < format.length()) {
                    id = "0".repeat(format.length() - plain.length()) + plain;
                }
                var suffix = Pattern.compile("(?iu)\"\\s*(шт\\.?|мм|м|кг|г|л|компл\\.?)\\s*\"\\s*$").matcher(format);
                if (suffix.find()) {
                    quantity += " " + suffix.group(1);
                }
            }
            return new Value(id, quantity, false);
        } catch (NumberFormatException e) {
            return Value.INVALID;
        }
    }

    private static ImportProblem problem(String text) {
        return new ImportProblem(text);
    }

    private static final class ImportProblem extends IllegalArgumentException {

        private ImportProblem(String message) {
            super(message);
        }
    }
}
