package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.AccessDeniedException;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.ContractLineRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.ProjectCostCalculation.ContractCost;
import ru.yurch.engflow.service.ProjectCostCalculation.InvoiceCost;
import ru.yurch.engflow.service.ProjectCostCalculation.InvoiceCosts;
import ru.yurch.engflow.service.ProjectCostCalculation.ItemCost;
import ru.yurch.engflow.service.ProjectCostCalculation.MoneyTotals;
import ru.yurch.engflow.service.ProjectCostCalculation.ProjectGroup;
import ru.yurch.engflow.service.ProjectCostCalculation.ProjectSummary;
import ru.yurch.engflow.service.ProjectCostCalculation.SelectionContext;

@Service
@Transactional(readOnly = true)
public class ProjectCostCalculationService {

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final MathContext DIVISION = MathContext.DECIMAL128;
    private final SupplierInvoiceService invoices;
    private final ProjectItemRepository items;
    private final ProjectRepository projects;
    private final ContractLineRepository contracts;
    private final SupplierInvoiceLineRepository lines;
    private final CurrentUserService users;
    private final AccessService access;
    private final Clock clock;

    public ProjectCostCalculationService(
            SupplierInvoiceService invoices,
            ProjectItemRepository items,
            ProjectRepository projects,
            ContractLineRepository contracts,
            SupplierInvoiceLineRepository lines,
            CurrentUserService users,
            AccessService access) {
        this.invoices = invoices;
        this.items = items;
        this.projects = projects;
        this.contracts = contracts;
        this.lines = lines;
        this.users = users;
        this.access = access;
        this.clock = Clock.systemDefaultZone();
    }

    /**
     * The caller supplies precise current scope, not a cross-product of selected
     * item and contract IDs.
     */
    public record Selection(Long projectId, Long contractLineId, Long projectItemId, BigDecimal quantity) {
    }

    private record Scope(Long projectId, Long contractLineId, Long itemId) {
    }

    private record Selected(ProjectItem item, ContractLine contract, BigDecimal quantity, BigDecimal fullQuantity) {
    }

    public ProjectCostCalculation calculate(Long projectId, Collection<Long> selectedIds) {
        return forLines(projectId, null, selectedIds);
    }

    public ProjectCostCalculation forLines(Long projectId, Collection<Long> contractIds, Collection<Long> selectedIds) {
        users.require();
        if (selectedIds == null || selectedIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для расчета стоимости");
        }
        var chosen = new LinkedHashSet<>(selectedIds);
        var selected = items.findByProjectIdOrderByIdAsc(projectId).stream().filter(i -> chosen.contains(i.getId())).toList();
        if (chosen.size() != selected.size()) {
            throw new IllegalArgumentException("Выбрана позиция другого проекта или несуществующая позиция");
        }
        if (contractIds == null || contractIds.isEmpty()) {
            return compute(selected.stream().map(i -> new Selected(i, null, i.getRequiredQuantity(), i.getRequiredQuantity())).toList(),
                    contractIds != null, contractIds == null);
        }
        var contractLines = loadContracts(Set.copyOf(contractIds));
        List<Selected> selection = new ArrayList<>();
        for (var c : contractLines.values()) {
            if (!c.getProject().getId().equals(projectId)) {
                throw new IllegalArgumentException("Договор не относится к проекту");
            }
            for (var i : selected) {
                BigDecimal quantity = ContractDemandService.required(i.getRequiredQuantity(), c);
                selection.add(new Selected(i, c, quantity, quantity));
            }
        }
        return compute(selection, false, false);
    }

    public ProjectCostCalculation forSelection(Collection<Selection> selections) {
        users.require();
        if (selections == null || selections.isEmpty()) {
            throw new IllegalArgumentException("Выберите позиции для расчета стоимости");
        }
        boolean oneInstallation = selections.iterator().next().contractLineId() == null;
        var projectIds = selections.stream().map(Selection::projectId).collect(Collectors.toSet());
        var contractIds = selections.stream().map(Selection::contractLineId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (oneInstallation && (projectIds.size() != 1 || !contractIds.isEmpty())
                || !oneInstallation && selections.stream().anyMatch(s -> s.contractLineId() == null)) {
            throw new IllegalArgumentException("Нельзя смешивать расчет на установку с расчетом по договорам");
        }
        var projectItems = items.findByProjectIdInOrderByIdAsc(projectIds).stream()
                .collect(Collectors.toMap(ProjectItem::getId, i -> i));
        var contractLines = loadContracts(contractIds);
        Map<Scope, Selected> selected = new LinkedHashMap<>();
        for (var s : selections) {
            var item = projectItems.get(s.projectItemId());
            var contract = s.contractLineId() == null ? null : contractLines.get(s.contractLineId());
            if (item == null || !item.getProject().getId().equals(s.projectId())
                    || !oneInstallation && (contract == null || !contract.getProject().getId().equals(s.projectId()))) {
                throw new IllegalArgumentException("Выбрана позиция другого проекта или договора");
            }
            var required = ContractDemandService.required(item.getRequiredQuantity(), contract);
            if (s.quantity() == null || s.quantity().signum() <= 0 || s.quantity().compareTo(required) > 0) {
                throw new IllegalArgumentException("Количество отличается от текущей потребности. Обновите комплектацию");
            }
            var key = new Scope(s.projectId(), s.contractLineId(), s.projectItemId());
            var existing = selected.putIfAbsent(key, new Selected(item, contract, s.quantity(), required));
            if (existing != null && existing.quantity().compareTo(s.quantity()) != 0) {
                throw new IllegalArgumentException("Для одной потребности выбраны разные количества");
            }
        }
        return compute(List.copyOf(selected.values()), oneInstallation, false);
    }

    private Map<Long, ContractLine> loadContracts(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var result = new LinkedHashMap<Long, ContractLine>();
        contracts.findByIdIn(ids).stream().filter(ProjectCostCalculationService::current)
                .sorted(Comparator.comparing(ContractLine::getId)).forEach(c -> result.put(c.getId(), c));
        if (result.size() != ids.size()) {
            throw new IllegalArgumentException("Договор не найден или не участвует в учете");
        }
        return result;
    }

    private static boolean current(ContractLine c) {
        return c.getStatus() == ContractStatus.ACTIVE || c.getStatus() == ContractStatus.COMPLETED;
    }

    private ProjectCostCalculation compute(List<Selected> selected, boolean oneInstallation, boolean legacyAll) {
        Set<Long> projectIds = selected.stream().map(s -> s.item().getProject().getId()).collect(Collectors.toSet());
        Set<Long> catalogIds = selected.stream().map(s -> s.item().getCatalogItem().getId()).collect(Collectors.toSet());
        Map<Long, InvoiceCost> latest = new LinkedHashMap<>();
        if (!catalogIds.isEmpty()) {
            for (var line : lines.findLatestCostPrices(catalogIds)) {
                Long catalog = line.getProcurementLine().getProjectItem().getCatalogItem().getId();
                latest.computeIfAbsent(catalog, id -> source(line));
            }
        }
        Map<Scope, List<InvoiceCost>> billed = new LinkedHashMap<>();
        if (!oneInstallation && !projectIds.isEmpty()) {
            for (var line : lines.findCostLinesForProjects(projectIds)) {
                var p = line.getProcurementLine();
                Long contract = legacyAll ? null : p.getProcurement().getContractLineId();
                var key = new Scope(p.getProcurement().getProject().getId(), contract, p.getProjectItem().getId());
                billed.computeIfAbsent(key, id -> new ArrayList<>()).add(source(line));
            }
        }
        var groups = selected.stream().collect(Collectors.groupingBy(s -> s.item().getCatalogItem().getId(),
                LinkedHashMap::new, Collectors.toList()));
        List<ItemCost> results = new ArrayList<>();
        Totals actual = new Totals();
        Totals estimate = new Totals();
        Map<Long, ContractLine> contexts = new LinkedHashMap<>();
        Map<Long, String> projectNames = new LinkedHashMap<>();
        int incomplete = 0;
        for (var entry : groups.entrySet()) {
            var item = entry.getValue().getFirst().item();
            var product = item.getCatalogItem();
            var recent = latest.get(entry.getKey());
            List<InvoiceCost> sources = new ArrayList<>();
            List<SelectionContext> selectedContexts = new ArrayList<>();
            BigDecimal quantity = ZERO;
            BigDecimal invoiced = ZERO;
            BigDecimal priced = ZERO;
            Totals rowActual = new Totals();
            Totals rowEstimate = new Totals();
            boolean ambiguous = false;
            for (var part : entry.getValue()) {
                var project = part.item().getProject();
                var c = part.contract();
                Long contractId = c == null ? null : c.getId();
                if (c != null) {
                    contexts.put(c.getId(), c);
                }
                projectNames.put(project.getId(), project.getDesignation());
                selectedContexts.add(new SelectionContext(project.getId(), project.getDesignation(), contractId,
                        c == null ? null : c.getContract().getNumber(), part.quantity()));
                quantity = quantity.add(part.quantity());
                if (oneInstallation) {
                    continue;
                }
                var matched = billed.getOrDefault(new Scope(project.getId(), contractId, part.item().getId()), List.of());
                if (part.quantity().compareTo(part.fullQuantity()) < 0 && !legacyAll) {
                    // Invoices are allocated to the project item/contract, not to sections of its
                    // configuration.
                    ambiguous = true;
                    rowActual.missingCoverage++;
                    continue;
                }
                BigDecimal partInvoiced = ZERO;
                for (InvoiceCost source : matched) {
                    sources.add(source);
                    partInvoiced = partInvoiced.add(source.quantity());
                    rowActual.add(source.currencyCode(), source.lineCost(), source.rubles());
                    if (source.hasPrice()) {
                        priced = priced.add(source.quantity());
                    }
                }
                invoiced = invoiced.add(partInvoiced);
                if (partInvoiced.compareTo(part.quantity()) < 0) {
                    rowActual.missingCoverage++;
                }
            }
            if (recent == null) {
                rowEstimate.missingPrices++;
            } else {
                BigDecimal amount = recent.unitPrice().multiply(quantity);
                rowEstimate.add(recent.currencyCode(), amount,
                        CurrencySupport.rubleEquivalent(recent.currencyCode(), amount, recent.exchangeRate()));
            }
            var actualResult = rowActual.result();
            if (!oneInstallation && (actualResult.missingCoverage() > 0 || rowActual.missingPrices > 0)) {
                incomplete++;
            }
            actual.merge(rowActual);
            estimate.merge(rowEstimate);
            results.add(new ItemCost(item.getId(), product.getDesignation(), product.getName(), sources, actualResult.totals(),
                    actualResult.missingPrices(), product.getUnit(), quantity, invoiced, priced, actualResult, rowEstimate.result(),
                    recent, selectedContexts, ambiguous));
        }
        long installations = oneInstallation ? 1 : contexts.values().stream().mapToLong(ContractLine::getQuantity).sum();
        String context = String.join(", ", projectNames.values());
        if (!contexts.isEmpty()) {
            context += " · Договоры " + contexts.values().stream().map(c -> "№ " + c.getContract().getNumber()).distinct()
                    .collect(Collectors.joining(", "));
        }
        var actualResult = actual.result();
        return new ProjectCostCalculation(results, actualResult.totals(), actualResult.missingPrices(), incomplete, context,
                installations, oneInstallation, actualResult, estimate.result());
    }

    public InvoiceCosts forInvoices(Collection<Long> committedIds) {
        users.require();
        if (committedIds == null || committedIds.isEmpty()) {
            throw new IllegalArgumentException("Выберите счета для расчета стоимости");
        }
        var ids = new LinkedHashSet<>(committedIds);
        for (Long id : ids) {
            if (!access.invoice(id)) {
                throw new AccessDeniedException("Счет недоступен для этого действия");
            }
            invoices.find(id);
        }
        var groups = new LinkedHashMap<GroupKey, List<InvoiceCost>>();
        var seen = new LinkedHashSet<Long>();
        Totals total = new Totals();
        for (var line : lines.findForInvoices(ids)) {
            if (line.getProcurementLine().getProcurement().getDeletedAt() != null) {
                continue;
            }
            var source = source(line);
            seen.add(source.invoiceId());
            total.add(source.currencyCode(), source.lineCost(), source.rubles());
            var key = new GroupKey(source.projectId(), source.projectDesignation(), source.contractLineId(), source.contractNumber());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(source);
        }
        var groupResults = new ArrayList<ProjectGroup>();
        groups.forEach((key, rows) -> groupResults.add(new ProjectGroup(key.project(), key.designation(), key.contract(), key.number(),
                moneyForSources(rows), List.copyOf(rows))));
        int without = ids.size() - seen.size();
        if (without > 0) {
            total.missingCoverage += without;
            groupResults.add(new ProjectGroup(null, "Без распределения", null, null,
                    new MoneyTotals(Map.of(), null, 0, 0, without), List.of()));
        }
        return new InvoiceCosts(ids.size(), List.copyOf(groupResults), total.result(), without);
    }

    private record GroupKey(Long project, String designation, Long contract, String number) {
    }

    public Map<Long, ProjectSummary> forProjects(Collection<Long> requested) {
        users.require();
        if (requested == null || requested.isEmpty()) {
            return Map.of();
        }
        var ids = new LinkedHashSet<>(requested);
        if (projects.findAllById(ids).size() != ids.size()) {
            throw new IllegalArgumentException("Проект не найден");
        }
        Map<Long, Totals> byContract = new LinkedHashMap<>();
        Map<Long, Totals> unallocated = new LinkedHashMap<>();
        for (var line : lines.findCostLinesForProjects(ids)) {
            var order = line.getProcurementLine().getProcurement();
            var c = order.getContractLine();
            if (c == null) {
                unallocated.computeIfAbsent(order.getProject().getId(), id -> new Totals()).add(line);
            } else if (current(c)) {
                byContract.computeIfAbsent(c.getId(), id -> new Totals()).add(line);
            }
        }
        var contexts = contracts.findAllByOrderByIdAsc().stream().filter(c -> ids.contains(c.getProject().getId()) && current(c))
                .collect(Collectors.groupingBy(c -> c.getProject().getId(), LinkedHashMap::new, Collectors.toList()));
        Map<Long, ProjectSummary> result = new LinkedHashMap<>();
        for (Long id : ids) {
            Totals total = new Totals();
            long installations = 0;
            List<ContractCost> detail = new ArrayList<>();
            for (var c : contexts.getOrDefault(id, List.of())) {
                var subtotal = byContract.getOrDefault(c.getId(), new Totals());
                installations += c.getQuantity();
                total.merge(subtotal);
                var value = subtotal.result();
                detail.add(new ContractCost(c.getContract().getId(), c.getId(), c.getContract().getNumber(), c.getQuantity(), value,
                        perUnit(value, c.getQuantity())));
            }
            var value = total.result();
            result.put(id, new ProjectSummary(id, installations, value, perUnit(value, installations), List.copyOf(detail),
                    unallocated.getOrDefault(id, new Totals()).result()));
        }
        return result;
    }

    private static BigDecimal perUnit(MoneyTotals value, long installations) {
        return installations <= 0 || value.rubles() == null ? null : value.rubles().divide(BigDecimal.valueOf(installations), DIVISION);
    }

    public List<InvoiceCost> priceHistory(Long catalogItemId) {
        users.require();
        if (catalogItemId == null) {
            throw new IllegalArgumentException("Выберите изделие");
        }
        return lines.findPriceHistory(Set.of(catalogItemId)).stream().map(ProjectCostCalculationService::source).toList();
    }

    public BigDecimal priceChangePercent(List<InvoiceCost> history) {
        if (history.size() < 2) {
            return null;
        }
        var first = history.getFirst();
        for (var previous : history.subList(1, history.size())) {
            boolean sameCurrency = first.currencyCode().equals(previous.currencyCode());
            BigDecimal latest = sameCurrency ? first.unitPrice() : first.unitPriceRubles();
            BigDecimal old = sameCurrency ? previous.unitPrice() : previous.unitPriceRubles();
            if (latest != null && old != null) {
                return old.signum() == 0 ? null : latest.subtract(old).multiply(BigDecimal.valueOf(100)).divide(old, DIVISION);
            }
        }
        return null;
    }

    private static InvoiceCost source(SupplierInvoiceLine line) {
        var invoice = line.getSupplierInvoice();
        var supplier = invoice.getSupplier();
        var item = line.getProcurementLine().getProjectItem().getCatalogItem();
        var p = line.getProcurementLine().getProcurement();
        var c = p.getContractLine();
        String supplierName = supplier.getShortName() == null || supplier.getShortName().isBlank()
                ? supplier.getName()
                : supplier.getShortName();
        BigDecimal cost = line.getLineTotal();
        return new InvoiceCost(line.getId(), invoice.getId(), invoice.getInvoiceNumber(), invoice.getInvoiceDate(), supplier.getId(),
                supplierName, line.getQuantity(), item.getUnit(), invoice.getCurrencyCode(), line.getUnitPrice(), cost,
                p.getProject().getId(), p.getProject().getDesignation(), p.getContractLineId(),
                c == null ? null : c.getContract().getNumber(), invoice.getExchangeRate(), invoice.getExchangeRateDate(),
                CurrencySupport.rubleEquivalent(invoice.getCurrencyCode(), cost, invoice.getExchangeRate()), item.getDesignation(),
                item.getName());
    }

    static MoneyTotals moneyForLines(Collection<SupplierInvoiceLine> invoiceLines) {
        Totals total = new Totals();
        invoiceLines.forEach(total::add);
        return total.result();
    }

    private static MoneyTotals moneyForSources(Collection<InvoiceCost> sources) {
        Totals total = new Totals();
        sources.forEach(s -> total.add(s.currencyCode(), s.lineCost(), s.rubles()));
        return total.result();
    }

    private static final class Totals {

        private final Map<String, BigDecimal> nativeTotals = new LinkedHashMap<>();
        private BigDecimal rubles;
        private int missingPrices;
        private int missingRates;
        private int missingCoverage;

        private void add(SupplierInvoiceLine line) {
            var invoice = line.getSupplierInvoice();
            BigDecimal amount = line.getLineTotal();
            add(invoice.getCurrencyCode(), amount,
                    CurrencySupport.rubleEquivalent(invoice.getCurrencyCode(), amount, invoice.getExchangeRate()));
        }

        private void add(String currency, BigDecimal amount, BigDecimal equivalent) {
            if (amount == null) {
                missingPrices++;
                return;
            }
            nativeTotals.merge(currency, amount, BigDecimal::add);
            if (equivalent == null) {
                missingRates++;
            } else {
                rubles = rubles == null ? equivalent : rubles.add(equivalent);
            }
        }

        private void merge(Totals other) {
            other.nativeTotals.forEach((currency, amount) -> nativeTotals.merge(currency, amount, BigDecimal::add));
            if (other.rubles != null) {
                rubles = rubles == null ? other.rubles : rubles.add(other.rubles);
            }
            missingPrices += other.missingPrices;
            missingRates += other.missingRates;
            missingCoverage += other.missingCoverage;
        }

        private MoneyTotals result() {
            return new MoneyTotals(nativeTotals, rubles, missingPrices, missingRates, missingCoverage);
        }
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
