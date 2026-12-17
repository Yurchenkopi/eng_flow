package ru.yurch.engflow.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.SupplierInvoiceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InvoiceRegistryControllerTest {

    @Test
    void missingPhysicalFileReturnsNotFoundInsteadOfServerError() {
        SupplierInvoiceService invoices = mock(SupplierInvoiceService.class);
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setId(7L);
        invoice.setFileStorageName("invoices/2026/supplier/missing.pdf");
        when(invoices.find(7L)).thenReturn(invoice);
        when(invoices.file(7L)).thenThrow(new SupplierInvoiceService.InvoiceFileMissingException("Файл не найден"));
        InvoiceRegistryController controller = new InvoiceRegistryController(
                invoices, mock(OrganizationService.class), mock(ProjectService.class),
                mock(ru.yurch.engflow.service.SupplierDeliveryService.class));

        ResponseStatusException exception = catchThrowableOfType(() -> controller.open(7L), ResponseStatusException.class);

        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
