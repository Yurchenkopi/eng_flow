package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import ru.yurch.engflow.model.DeliveryTermType;
import ru.yurch.engflow.model.MeasurementUnit;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryTermAndQuantityTest {

    @Test
    void calendarDaysAreAddedToPaymentSubmittedDate() {
        assertThat(SupplierInvoiceService.calculateDate(
                LocalDate.of(2026, 9, 17), DeliveryTermType.CALENDAR_DAYS, 30))
                .isEqualTo(LocalDate.of(2026, 10, 17));
    }

    @Test
    void workingDaysSkipSaturdayAndSunday() {
        assertThat(SupplierInvoiceService.calculateDate(
                LocalDate.of(2026, 9, 18), DeliveryTermType.WORKING_DAYS, 1))
                .isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(SupplierInvoiceService.calculateDate(
                LocalDate.of(2026, 9, 17), DeliveryTermType.WORKING_DAYS, 3))
                .isEqualTo(LocalDate.of(2026, 9, 22));
    }

    @Test
    void quantityStepIsCentralizedForSupportedUnits() {
        assertUnit("шт.", "1", "2", "2.1");
        assertUnit("кг", "0.1", "1.5", "1.55");
        assertUnit("м", "0.1", "2.5", "2.55");
    }

    private void assertUnit(String name, String step, String valid, String invalid) {
        MeasurementUnit unit = new MeasurementUnit();
        unit.setName(name);
        assertThat(unit.getQuantityStep()).isEqualByComparingTo(step);
        assertThat(unit.isValidQuantity(new BigDecimal(valid))).isTrue();
        assertThat(unit.isValidQuantity(new BigDecimal(invalid))).isFalse();
    }
}
