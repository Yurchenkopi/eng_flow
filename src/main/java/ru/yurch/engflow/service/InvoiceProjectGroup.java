package ru.yurch.engflow.service;

import java.util.List;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.SupplierInvoiceLine;

public record InvoiceProjectGroup(Project project, List<SupplierInvoiceLine> lines, InvoiceAmountSummary summary) {
}
