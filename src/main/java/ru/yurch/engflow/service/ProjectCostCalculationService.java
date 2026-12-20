package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.SupplierInvoiceLine;

@Service
public class ProjectCostCalculationService {

    private final SupplierInvoiceService invoices;
    private final ProjectItemService projectItems;
    private final Clock clock;

    @Autowired
    public ProjectCostCalculationService(SupplierInvoiceService invoices, ProjectItemService projectItems) {
        this(invoices, projectItems, Clock.systemDefaultZone());
    }

    ProjectCostCalculationService(SupplierInvoiceService invoices, ProjectItemService projectItems, Clock clock) {
        this.invoices = invoices;
        this.projectItems = projectItems;
        this.clock = clock;
    }

    public ProjectCostCalculation calculate(Long projectId, Collection<Long> selectedIds) {
        return forLines(projectId, null, selectedIds);
    }

    public ProjectCostCalculation forLines(Long projectId, Collection<Long> contracts, Collection<Long> selectedIds) {
        if (contracts != null && !contracts.isEmpty() && selectedIds != null && selectedIds.isEmpty()) {
            return new ProjectCostCalculation(List.of(), Map.of(), 0, 0);
        }
        if (selectedIds == null || selectedIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для расчета стоимости");
        }
        var ids = new java.util.LinkedHashSet<>(selectedIds);
        Map<Long, ProjectItem> selected = new LinkedHashMap<>();
        projectItems.findByProject(projectId).stream().filter(item -> ids.contains(item.getId()))
                .forEach(item -> selected.put(item.getId(), item));
        if (selected.size() != ids.size()) {
            throw new IllegalArgumentException("Выбрана позиция другого проекта или несуществующая позиция");
        }
        Map<Long, List<SupplierInvoiceLine>> grouped = new LinkedHashMap<>();
        invoices.linesForProjectItems(projectId, ids).stream()
                .filter(l -> contracts == null || (l.getProcurementLine().getProcurement().getContractLineId() == null
                        ? contracts.isEmpty()
                        : contracts.contains(l.getProcurementLine().getProcurement().getContractLineId())))
                .forEach(line -> grouped
                        .computeIfAbsent(line.getProcurementLine().getProjectItem().getId(), ignored -> new ArrayList<>()).add(line));
        List<ProjectCostCalculation.ItemCost> items = new ArrayList<>();
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        int missing = 0;
        int incompleteItems = 0;
        for (ProjectItem item : selected.values()) {
            List<ProjectCostCalculation.InvoiceCost> invoiceCosts = new ArrayList<>();
            Map<String, BigDecimal> itemTotals = new LinkedHashMap<>();
            int itemMissing = 0;
            for (SupplierInvoiceLine line : grouped.getOrDefault(item.getId(), List.of())) {
                BigDecimal cost = line.getLineTotal();
                String currencyCode = line.getSupplierInvoice().getCurrencyCode();
                if (cost == null) {
                    missing++;
                    itemMissing++;
                } else {
                    itemTotals.merge(currencyCode, cost, BigDecimal::add);
                    totals.merge(currencyCode, cost, BigDecimal::add);
                }
                var invoice = line.getSupplierInvoice();
                var supplier = invoice.getSupplier();
                String supplierName = supplier.getShortName() == null ? supplier.getName() : supplier.getShortName();
                invoiceCosts.add(new ProjectCostCalculation.InvoiceCost(invoice.getInvoiceNumber(), invoice.getInvoiceDate(),
                        supplierName, line.getQuantity(), item.getCatalogItem().getUnit(), currencyCode, line.getUnitPrice(), cost));
            }
            if (invoiceCosts.isEmpty() || itemMissing > 0) {
                incompleteItems++;
            }
            items.add(new ProjectCostCalculation.ItemCost(item.getId(), item.getCatalogItem().getDesignation(),
                    item.getCatalogItem().getName(), invoiceCosts, itemTotals, itemMissing));
        }
        return new ProjectCostCalculation(items, totals, missing, incompleteItems);
    }

    public Map<Long, PlannedDeliveryInfo> plannedDeliveries(
            Long projectId,
            Collection<ProjectItem> items,
            Map<Long, ProcurementProgress> progress) {
        if (items.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = items.stream().map(ProjectItem::getId).toList();
        LocalDate today = LocalDate.now(clock);
        Map<Long, PlannedDeliveryInfo> result = new LinkedHashMap<>();
        for (var row : invoices.outstandingDates(projectId, ids)) {
            Long id = (Long) row[0];
            LocalDate date = (LocalDate) row[1];
            boolean paid = row[2] != null;
            boolean preliminary = !paid && row[3] != ru.yurch.engflow.model.DeliveryTermType.FIXED_DATE;
            var state = progress.get(id);
            if (state != null && state.receivedQuantity().compareTo(state.requiredQuantity()) >= 0) {
                continue;
            }
            var next = new PlannedDeliveryInfo(date, paid && date.isBefore(today), preliminary);
            result.merge(id, next, (old, value) -> {
                if (old.overdue() != value.overdue()) {
                    return old.overdue() ? old : value;
                }
                if (old.date().equals(value.date())) {
                    return old.preliminary() ? value : old;
                }
                // Show the earliest missed deadline, otherwise the final expected delivery.
                if (old.overdue()) {
                    return old.date().isBefore(value.date()) ? old : value;
                }
                return old.date().isAfter(value.date()) ? old : value;
            });
        }
        return result;
    }
}
