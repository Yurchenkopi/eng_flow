package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CostWorkbookTest {

    @Test
    void amountsAreNumericAndMissingValuesRemainBlank() throws Exception {
        byte[] bytes = CostWorkbook.workbook("ИТ123 / договор № 1", List.of("Изделие", "Цена", "Сумма"),
                List.of(Arrays.asList("A", new BigDecimal("10.125"), new BigDecimal("20.25")),
                        Arrays.asList("B", null, null)));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).contains("ИТ123");
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).contains("Дата");
            assertThat(sheet.getRow(4).getCell(1).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(4).getCell(2).getNumericCellValue()).isEqualTo(20.25);
            assertThat(sheet.getRow(5).getCell(1)).isNull();
        }
    }
}
