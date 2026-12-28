package ru.yurch.engflow.service;

import ru.yurch.engflow.model.MeasurementUnit;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.security.AccessService;

@Service
@Transactional(readOnly = true)
public class BatchProcurementService {

    public record Selection(Long projectId, Long contractId, Set<Long> scope, List<String> entries) {

        public Selection {
            scope = Set.copyOf(scope);
            entries = List.copyOf(entries);
        }
    }

    private record Key(Long lineId, Long itemId) {
    }

    public record Row(Long lineId, Long projectId, String project, String contract, Long itemId, Long catalogId,
            String designation, String name, String unit, BigDecimal step, BigDecimal selectedNeed,
            BigDecimal remaining, BigDecimal suggested, Set<Long> suppliers) {
    }

    private final ContractService contracts;
    private final ContractDemandService demand;
    private final ProcurementService procurements;
    private final CatalogItemRepository catalog;
    private final ProjectRepository projects;
    private final ru.yurch.engflow.repository.ProjectItemRepository items;
    private final AccessService access;

    public BatchProcurementService(
            ContractService contracts,
            ContractDemandService demand,
            ProcurementService procurements,
            CatalogItemRepository catalog,
            ProjectRepository projects,
            AccessService access,
            ru.yurch.engflow.repository.ProjectItemRepository items) {
        this.contracts = contracts;
        this.demand = demand;
        this.procurements = procurements;
        this.catalog = catalog;
        this.projects = projects;
        this.items = items;
        this.access = access;
    }

    public List<Row> plan(Selection selection) {
        if ((selection.projectId() == null) == (selection.contractId() == null)) {
            throw new IllegalArgumentException("Выберите проект или договор");
        }
        var members = selection.projectId() != null
                ? contracts.forProject(selection.projectId())
                : contracts.details(selection.contractId());
        var valid = members.stream().filter(l -> l.getStatus() == ContractStatus.ACTIVE)
                .map(ContractLine::getId).collect(Collectors.toSet());
        if (!valid.containsAll(selection.scope()) || selection.scope().isEmpty()) {
            throw new IllegalArgumentException("Выбранный контекст изменился. Обновите комплектацию");
        }
        Map<Key, Set<Long>> selected = parse(selection.entries(), selection.scope());
        var summary = demand.calculate(selection.scope());
        var ids = summary.products().stream().map(p -> p.catalogId()).toList();
        var products = catalog.findByIdIn(ids).stream().collect(Collectors.toMap(p -> p.getId(), p -> p));
        List<Row> rows = new ArrayList<>();
        Map<Long, Boolean> permitted = new LinkedHashMap<>();
        for (var product : summary.products()) {
            var item = products.get(product.catalogId());
            for (var part : product.parts()) {
                var key = new Key(part.lineId(), part.itemId());
                Set<Long> selectedAllocations = selected.remove(key);
                if (selectedAllocations == null) {
                    continue;
                }
                if (!permitted.computeIfAbsent(part.projectId(), access::project)) {
                    throw new AccessDeniedException("Недостаточно прав для закупки по проекту " + part.designation());
                }
                var matched = part.allocations().stream().filter(a -> selectedAllocations.contains(a.id())).toList();
                if (matched.size() != selectedAllocations.size()) {
                    throw new IllegalArgumentException("Инженерные распределения изменились. Обновите комплектацию");
                }
                BigDecimal need = matched.stream().map(a -> a.required()).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal remaining = part.balance().unplanned();
                var supplierIds = item.getItemSuppliers().stream().map(s -> s.getSupplier().getId()).collect(Collectors.toSet());
                rows.add(new Row(part.lineId(), part.projectId(), part.designation(), part.number(), part.itemId(), product.catalogId(),
                        product.designation(), product.name(), product.unit(), item.getQuantityStep(), need, remaining,
                        need.min(remaining), supplierIds));
            }
        }
        if (!selected.isEmpty() || rows.isEmpty()) {
            throw new IllegalArgumentException("Выбранные изделия отсутствуют в текущем контексте");
        }
        rows.sort(java.util.Comparator.comparing(Row::catalogId).thenComparing(Row::lineId).thenComparing(Row::itemId));
        return List.copyOf(rows);
    }

    private Map<Key, Set<Long>> parse(Collection<String> entries, Set<Long> scope) {
        Map<Key, Set<Long>> selected = new LinkedHashMap<>();
        try {
            for (String value : entries) {
                String[] parts = value.split(":", -1);
                if (parts.length != 3) {
                    throw new IllegalArgumentException("Некорректный выбор");
                }
                var key = new Key(Long.valueOf(parts[0]), Long.valueOf(parts[1]));
                if (!scope.contains(key.lineId())) {
                    throw new IllegalArgumentException("Выбор выходит за границы контекста");
                }
                Set<Long> allocations = selected.computeIfAbsent(key, k -> new LinkedHashSet<>());
                for (String id : parts[2].split("[.]")) {
                    allocations.add(Long.valueOf(id));
                }
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Некорректный выбор изделий");
        }
        return selected;
    }

    @Transactional
    public List<Procurement> create(
            Selection selection,
            List<Row> preview,
            List<BigDecimal> quantities,
            Long supplier,
            boolean allowUnlistedSupplier) {
        if (supplier == null || quantities == null || quantities.size() != preview.size()) {
            throw new IllegalArgumentException("Укажите поставщика и количества");
        }
        // Acquire every project lock before recalculating the current balances.
        preview.stream().map(Row::projectId).distinct().sorted().forEach(p -> projects.findByIdForUpdate(p).orElseThrow());
        items.lockItems(preview.stream().map(Row::itemId).distinct().sorted().toList());
        var current = plan(selection);
        if (!current.equals(preview)) {
            throw new IllegalArgumentException("Комплектация или закупочные остатки изменились. Проверьте обновлённые количества");
        }
        Map<Long, List<Integer>> grouped = new LinkedHashMap<>();
        for (int i = 0; i < preview.size(); i++) {
            var row = preview.get(i);
            BigDecimal quantity = quantities.get(i);
            if (quantity == null || quantity.signum() < 0 || !MeasurementUnit.matchesStep(quantity, row.step())) {
                throw new IllegalArgumentException("Недопустимое количество для " + row.name());
            }
            if (quantity.signum() == 0) {
                continue;
            }
            if (quantity.compareTo(row.remaining()) > 0) {
                throw new IllegalArgumentException("Количество превышает незапланированный остаток для " + row.name());
            }
            if (!allowUnlistedSupplier && !row.suppliers().contains(supplier)) {
                throw new IllegalArgumentException("Поставщик не указан для " + row.name() + ". Подтвердите выбор");
            }
            grouped.computeIfAbsent(row.lineId(), k -> new ArrayList<>()).add(i);
        }
        if (grouped.isEmpty()) {
            throw new IllegalArgumentException("Укажите положительное количество хотя бы для одной позиции");
        }
        List<Procurement> created = new ArrayList<>();
        for (var entry : grouped.entrySet()) {
            var indexes = entry.getValue();
            var row = preview.get(indexes.getFirst());
            created.add(procurements.createFromConfiguration(row.projectId(), supplier,
                    indexes.stream().map(i -> preview.get(i).itemId()).toList(), indexes.stream().map(quantities::get).toList(),
                    allowUnlistedSupplier, entry.getKey()));
        }
        return created;
    }
}
