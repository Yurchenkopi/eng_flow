package ru.yurch.engflow.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.format.DateTimeFormatter;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.model.MaterialTransfer;

@Service
public class MaterialTransferExportService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    public byte[] xlsx(MaterialTransfer transfer) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Материалы для накладной");
            var title = sheet.createRow(0);
            title.createCell(0).setCellValue("Материалы для накладной");
            title.createCell(1).setCellValue(transfer.getProject().getDesignation());
            var meta = sheet.createRow(1);
            meta.createCell(0).setCellValue("Дата");
            meta.createCell(1).setCellValue(DATE.format(transfer.getTransferDate()));
            meta.createCell(3).setCellValue("Получатель");
            meta.createCell(4).setCellValue(displayName(transfer.getRecipientOrganization().getShortName(),
                    transfer.getRecipientOrganization().getName()));
            String[] headers = {"№", "Обозначение", "Наименование", "Количество", "Ед.", "Счет", "Получатель"};
            var header = sheet.createRow(3);
            Font font = workbook.createFont();
            font.setBold(true);
            CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFont(font);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            for (int column = 0; column < headers.length; column++) {
                header.createCell(column).setCellValue(headers[column]);
                header.getCell(column).setCellStyle(headerStyle);
            }
            int rowNumber = 4;
            for (int index = 0; index < transfer.getItems().size(); index++) {
                var item = transfer.getItems().get(index);
                var row = sheet.createRow(rowNumber++);
                row.createCell(0).setCellValue(index + 1);
                row.createCell(1).setCellValue(value(item.getProjectItem().getCatalogItem().getDesignation()));
                row.createCell(2).setCellValue(item.getProjectItem().getCatalogItem().getName());
                row.createCell(3).setCellValue(item.getQuantity().stripTrailingZeros().toPlainString());
                row.createCell(4).setCellValue(item.getProjectItem().getCatalogItem().getUnit());
                row.createCell(5).setCellValue(invoiceSummary(item));
                row.createCell(6).setCellValue(displayName(transfer.getRecipientOrganization().getShortName(),
                        transfer.getRecipientOrganization().getName()));
            }
            int[] widths = {7, 24, 40, 14, 10, 42, 32};
            for (int column = 0; column < widths.length; column++) {
                sheet.setColumnWidth(column, widths[column] * 256);
            }
            workbook.write(output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось сформировать XLSX", exception);
        }
    }

    private String invoiceSummary(ru.yurch.engflow.model.MaterialTransferItem item) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (var allocation : item.getInvoiceAllocations()) {
            var invoice = allocation.getSupplierInvoiceLine().getSupplierInvoice();
            parts.add("№" + invoice.getInvoiceNumber() + " от " + DATE.format(invoice.getInvoiceDate()) + " — "
                    + allocation.getQuantity().stripTrailingZeros().toPlainString() + " "
                    + item.getProjectItem().getCatalogItem().getUnit());
        }
        if (item.getUnallocatedQuantity().signum() > 0) {
            parts.add("Счет не указан — " + item.getUnallocatedQuantity().stripTrailingZeros().toPlainString() + " "
                    + item.getProjectItem().getCatalogItem().getUnit());
        }
        return String.join("\n", parts);
    }

    private String displayName(String shortName, String name) {
        return shortName == null || shortName.isBlank() ? name : shortName;
    }

    private String value(String value) {
        return value == null ? "" : value;
    }
}
