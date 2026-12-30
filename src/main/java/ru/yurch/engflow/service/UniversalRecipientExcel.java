package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipInputStream;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.web.multipart.MultipartFile;

/** Read-only import into the letter editor; nothing is sent or saved. */
public final class UniversalRecipientExcel {

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ROWS = 1000;
    private static final int MAX_COLUMNS = 64;
    private static final Set<String> EMAIL_HEADERS = Set.of("email", "e-mail", "электронная почта", "почта", "адрес электронной почты");
    private static final Set<String> NAME_HEADERS = Set.of("имя", "фио", "ф.и.о.", "имя для обращения", "контактное лицо", "name");

    private UniversalRecipientExcel() {
    }

    public record Address(String email, String name) {
    }

    public record Result(List<Address> addresses, int duplicates) {
    }

    public static Result read(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw new IllegalArgumentException("Выберите непустой Excel-файл размером до 2 МиБ.");
        }
        try {
            String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
            byte[] data = file.getBytes();
            FileMagic magic = FileMagic.valueOf(data);
            if (name.endsWith(".xlsx") && magic == FileMagic.OOXML) {
                checkArchive(data);
            } else if (!name.endsWith(".xls") || magic != FileMagic.OLE2) {
                throw new IllegalArgumentException("Поддерживаются только файлы XLSX и XLS.");
            }
            try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(data))) {
                if (workbook.getNumberOfSheets() == 0) {
                    throw new IllegalArgumentException("В файле нет листов.");
                }
                var sheet = workbook.getSheetAt(0);
                if (sheet.getLastRowNum() >= MAX_ROWS) {
                    throw new IllegalArgumentException("Первый лист содержит более 1000 строк.");
                }
                return addresses(sheet);
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new IllegalArgumentException("Не удалось прочитать Excel. Проверьте формат и отсутствие защиты файла.");
        }
    }

    private static void checkArchive(byte[] data) throws IOException {
        int total = 0;
        int entries = 0;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            while (zip.getNextEntry() != null) {
                if (++entries > 1000) {
                    throw new IllegalArgumentException("Слишком сложная структура Excel-файла.");
                }
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_EXPANDED_BYTES) {
                        throw new IllegalArgumentException("Слишком большой объём данных в Excel-файле.");
                    }
                }
            }
        }
    }

    private static Result addresses(Iterable<Row> sheet) {
        var addresses = new ArrayList<Address>();
        var seen = new HashSet<String>();
        int duplicates = 0;
        int emailColumn = 0;
        int nameColumn = 1;
        boolean first = true;
        for (Row row : sheet) {
            if (row.getLastCellNum() > MAX_COLUMNS) {
                throw error(row, "не более 64 столбцов");
            }
            if (first) {
                if (empty(row)) {
                    continue;
                }
                first = false;
                int emailHeader = header(row, EMAIL_HEADERS);
                if (emailHeader >= 0) {
                    emailColumn = emailHeader;
                    nameColumn = header(row, NAME_HEADERS);
                    continue;
                }
            }
            String email = value(row, emailColumn);
            String name = nameColumn < 0 ? "" : value(row, nameColumn);
            if (email.isBlank() && name.isBlank()) {
                continue;
            }
            RfqDocuments.Recipient recipient;
            try {
                recipient = new RfqDocuments.Recipient(email, name, null, null, "");
                UniversalLetterComposer.recipients(List.of(recipient), "");
            } catch (IllegalArgumentException ex) {
                throw error(row, "проверьте электронный адрес и имя получателя");
            }
            if (!seen.add(recipient.email())) {
                duplicates++;
                continue;
            }
            if (addresses.size() >= UniversalLetterComposer.MAX_RECIPIENTS) {
                throw error(row, "не более 100 разных получателей");
            }
            addresses.add(new Address(recipient.email(), recipient.name()));
        }
        if (addresses.isEmpty()) {
            throw new IllegalArgumentException("На первом листе не найдено адресов.");
        }
        return new Result(List.copyOf(addresses), duplicates);
    }

    private static boolean empty(Row row) {
        for (Cell cell : row) {
            if (cell.getCellType() != CellType.BLANK && (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().isBlank())) {
                return false;
            }
        }
        return true;
    }

    private static int header(Row row, Set<String> labels) {
        int result = -1;
        for (Cell cell : row) {
            if (cell.getCellType() == CellType.STRING
                    && labels.contains(cell.getStringCellValue().strip().toLowerCase(Locale.ROOT))) {
                if (result >= 0) {
                    throw error(row, "повторяющийся заголовок столбца");
                }
                result = cell.getColumnIndex();
            }
        }
        return result;
    }

    private static String value(Row row, int column) {
        Cell cell = row.getCell(column);
        if (cell == null || cell.getCellType() == CellType.BLANK) {
            return "";
        }
        if (cell.getCellType() != CellType.STRING) {
            throw error(row, "адрес и имя должны быть текстом, без формул");
        }
        return cell.getStringCellValue().strip();
    }

    private static IllegalArgumentException error(Row row, String message) {
        return new IllegalArgumentException("Строка " + (row.getRowNum() + 1) + ": " + message + ".");
    }
}
