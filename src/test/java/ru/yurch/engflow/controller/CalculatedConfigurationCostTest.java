package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.service.CalculatedConfigurationService;
import ru.yurch.engflow.service.CalculatedConfigurationService.Filter;
import ru.yurch.engflow.service.CalculatedConfigurationService.Part;
import ru.yurch.engflow.service.CalculatedConfigurationService.QuickFilter;
import ru.yurch.engflow.service.CalculatedConfigurationService.Row;
import ru.yurch.engflow.service.CalculatedConfigurationService.View;
import ru.yurch.engflow.service.ContractDemandService.Contribution;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectCostCalculationService;
import ru.yurch.engflow.service.ProjectCostCalculationService.Selection;
import ru.yurch.engflow.service.SupplierInvoiceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CalculatedConfigurationCostTest {

    @Test
    void selectionIsPrecisePerContractAndOnlyVisibleQuantityIsUsed() {
        var a = contribution(1L, 10L, 100L);
        var b = contribution(2L, 10L, 100L);
        var c = contribution(2L, 11L, 101L);
        var row = new Row(null, "", "", "", BigDecimal.TEN, List.of(part(a, "2"), part(b, "5"), part(c, "3")));
        var view = new View(3, List.of(row), List.of(), Set.of(), true, Map.of(), QuickFilter.ALL);
        assertThat(CalculatedConfigurationView.selectedCosts(view, List.of("1:100", "2:101", "1:100", "99:100")))
                .containsExactly(new Selection(10L, 1L, 100L, new BigDecimal("2")),
                        new Selection(11L, 2L, 101L, new BigDecimal("3")));
    }

    @Test
    void selectionHiddenByFilterNeverFallsBackToWholeContract() {
        var configuration = mock(CalculatedConfigurationService.class);
        var invoices = mock(SupplierInvoiceService.class);
        var costs = mock(ProjectCostCalculationService.class);
        var presentation = new CalculatedConfigurationView(configuration, invoices, mock(OrganizationService.class),
                mock(AccessService.class), costs);
        var filter = new Filter("hidden", null, null, null, null, null, null, null, "name", "asc", null,
                List.of("1:100"));
        when(configuration.view(List.of(), ContractStatus.ACTIVE, filter))
                .thenReturn(new View(0, List.of(), List.of(), Set.of(), true, Map.of(), QuickFilter.ALL));
        var model = new ExtendedModelMap();
        presentation.populate(model, List.of(), ContractStatus.ACTIVE, filter, "/projects/1/configuration");
        assertThat(model.get("costNotice")).isNotNull();
        assertThat(model.get("cost")).isNull();
        assertThat(model.get("costCalculation")).isNull();
        verifyNoInteractions(costs, invoices);
    }

    private Contribution contribution(Long line, Long project, Long item) {
        return new Contribution(line, "№1", line, project, "ИТ123", item, 1, BigDecimal.TEN, BigDecimal.TEN,
                List.of(), null, null);
    }

    private Part part(Contribution source, String visible) {
        return new Part(source, new BigDecimal(visible), BigDecimal.ZERO, true, List.of(), "");
    }
}
