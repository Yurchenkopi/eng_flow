package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

public final class CostWorkbook {

    private CostWorkbook() {
    }

    public static byte[] workbook(String title, List<String> headers, List<List<?>> rows) {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Расчёт стоимости");
            sheet.createRow(0).createCell(0).setCellValue(title);
            sheet.createRow(1).createCell(0).setCellValue(
                    "Дата формирования: " + LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy")));
            var header = sheet.createRow(3);
            Font bold = workbook.createFont();
            bold.setBold(true);
            CellStyle heading = workbook.createCellStyle();
            heading.setFont(bold);
            CellStyle numeric = workbook.createCellStyle();
            numeric.setDataFormat(workbook.createDataFormat().getFormat("#,##0.########"));
            numeric.setAlignment(HorizontalAlignment.RIGHT);
            for (int i = 0; i < headers.size(); i++) {
                var cell = header.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(heading);
                sheet.setColumnWidth(i, Math.min(42, Math.max(14, headers.get(i).length() + 4)) * 256);
            }
            int index = 4;
            for (var values : rows) {
                var row = sheet.createRow(index++);
                for (int i = 0; i < values.size(); i++) {
                    var value = values.get(i);
                    if (value == null) {
                        continue;
                    }
                    var cell = row.createCell(i);
                    if (value instanceof Number number) {
                        cell.setCellValue(number.doubleValue());
                        cell.setCellStyle(numeric);
                    } else {
                        cell.setCellValue(value.toString());
                    }
                }
            }
            sheet.createFreezePane(0, 4);
            workbook.write(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось сформировать Excel", exception);
        }
    }
}
