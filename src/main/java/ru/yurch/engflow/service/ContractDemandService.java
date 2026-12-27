package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.repository.ProjectItemRepository;

@Service
@Transactional(readOnly = true)
public class ContractDemandService {

    public record Allocation(Long id, Long assemblyId, String assembly, Long subsectionId, String subsection, String appliesFor,
            BigDecimal perUnit, BigDecimal required, BigDecimal transferred) {
    }

    public record Contribution(Long contractId, String number, Long lineId, Long projectId, String designation, Long itemId,
            int units, BigDecimal perUnit, BigDecimal required, List<Allocation> allocations, Balance balance, Flow flow) {

        public ProcurementProgress progress() {
            return ProcurementService.progress(required, balance.planned(), balance.requested(), balance.ordered(), balance.received());
        }
    }

    public record Product(Long catalogId, String designation, String name, String unit, BigDecimal required, List<Contribution> parts) {

        public ProcurementProgress progress() {
            var b = balance();
            return ProcurementService.progress(required, parts.stream().map(c -> c.required().min(c.balance().planned()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add),
                    parts.stream().map(c -> c.required().min(c.balance().requested()))
                            .reduce(BigDecimal.ZERO, BigDecimal::add),
                    required.subtract(b.unordered()), required.subtract(b.missing()));
        }

        public Flow flow() {
            return parts.stream().map(Contribution::flow).reduce(Flow::sum).orElseThrow();
        }

        public Balance balance() {
            return parts.stream().map(Contribution::balance).reduce(Balance::sum).orElseThrow();
        }
    }

    public record Demand(long units, List<Product> products) {
    }

    private final org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate jdbc;
    private final ru.yurch.engflow.repository.ContractLineRepository lines;
    private final ContractService contracts;

    public List<ContractLine> active(Long project) {
        return contracts.forProject(project).stream().filter(l -> l.getStatus() == ContractStatus.ACTIVE).toList();
    }

    public ContractLine require(Long project, Long id) {
        var rows = active(project);
        if (id == null && rows.size() == 1) {
            return rows.getFirst();
        }
        return rows.stream().filter(l -> l.getId().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Выберите действующий договор проекта"));
    }

    public static BigDecimal required(BigDecimal perUnit, ContractLine line) {
        return line == null ? perUnit : perUnit.multiply(BigDecimal.valueOf(line.getQuantity()));
    }

    public Demand calculate(Set<Long> ids) {
        var selected = lines.findByIdIn(ids);
        if (selected.size() != ids.size()) {
            throw new IllegalArgumentException("Позиция договора не найдена");
        }
        return calculate(selected, ContractStatus.ACTIVE);
    }

    public record Balance(BigDecimal planned, BigDecimal requested, BigDecimal ordered, BigDecimal received,
            BigDecimal transferred, BigDecimal unplanned, BigDecimal unordered, BigDecimal missing, BigDecimal excess) {

        static Balance sum(Balance a, Balance b) {
            return new Balance(a.planned.add(b.planned), a.requested.add(b.requested), a.ordered.add(b.ordered),
                    a.received.add(b.received), a.transferred.add(b.transferred), a.unplanned.add(b.unplanned),
                    a.unordered.add(b.unordered), a.missing.add(b.missing), a.excess.add(b.excess));
        }
    }

    public record Flow(BigDecimal unrequested, BigDecimal awaitingInvoice, BigDecimal awaitingPayment,
            BigDecimal awaitingDelivery, BigDecimal received, BigDecimal forWorkshop) {

        private static Flow sum(Flow a, Flow b) {
            return new Flow(a.unrequested.add(b.unrequested), a.awaitingInvoice.add(b.awaitingInvoice),
                    a.awaitingPayment.add(b.awaitingPayment), a.awaitingDelivery.add(b.awaitingDelivery),
                    a.received.add(b.received), a.forWorkshop.add(b.forWorkshop));
        }
    }

    private record Key(long line, long source) {
    }

    private static class Activity {

        private BigDecimal planned = BigDecimal.ZERO;
        private BigDecimal requested = BigDecimal.ZERO;
        private BigDecimal ordered = BigDecimal.ZERO;
        private BigDecimal received = BigDecimal.ZERO;

        private BigDecimal awaitingInvoice = BigDecimal.ZERO;
        private BigDecimal billedBeyondRequest = BigDecimal.ZERO;
        private BigDecimal awaitingPayment = BigDecimal.ZERO;
        private BigDecimal awaitingDelivery = BigDecimal.ZERO;

        Flow flow(BigDecimal required, List<Allocation> allocations, BigDecimal sent) {
            BigDecimal workshopDemand = allocations.stream().filter(a -> a.subsectionId() != null)
                    .map(a -> a.required().subtract(a.transferred()).max(BigDecimal.ZERO))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return new Flow(required.subtract(requested).max(BigDecimal.ZERO), awaitingInvoice, awaitingPayment,
                    awaitingDelivery, received, workshopDemand.min(received.subtract(sent).max(BigDecimal.ZERO)));
        }

        Balance balance(BigDecimal required, BigDecimal sent) {
            return new Balance(planned, requested, ordered, received, sent,
                    required.subtract(planned.max(ordered).max(received)).max(BigDecimal.ZERO),
                    required.subtract(ordered).max(BigDecimal.ZERO),
                    required.subtract(received).max(BigDecimal.ZERO), ordered.max(received).subtract(required).max(BigDecimal.ZERO));
        }
    }

    private Map<Key, Activity> operations(Set<Long> ids) {
        Map<Key, Activity> result = new LinkedHashMap<>();
        String sql = """
                select p.contract_line_id,l.project_item_id,l.requested_quantity,coalesce(v.covered,0),
                  coalesce(b.ordered,0),coalesce(d.qty,0),coalesce(b.billed,0),
                  coalesce(b.awaiting_payment,0),coalesce(b.awaiting_delivery,0)
                from procurements p join procurement_lines l on l.procurement_id=p.id
                left join rfq_purchase_coverage v on v.procurement_id=p.id and v.project_item_id=l.project_item_id
                left join (
                    select s.procurement_line_id, sum(s.quantity) billed,
                        sum(case when i.payment_submitted_date is not null then s.quantity else 0 end) ordered,
                        sum(case when i.paid_date is null then s.quantity else 0 end) awaiting_payment,
                        sum(case when i.paid_date is not null then
                            greatest(s.quantity-coalesce(r.qty,0),0) else 0 end) awaiting_delivery
                    from supplier_invoice_lines s join supplier_invoices i on i.id=s.supplier_invoice_id
                    join procurement_lines pl on pl.id=s.procurement_line_id
                    join procurements po on po.id=pl.procurement_id
                    left join (select supplier_invoice_line_id,sum(quantity) qty from supplier_delivery_lines
                               group by supplier_invoice_line_id) r on r.supplier_invoice_line_id=s.id
                    where po.contract_line_id in (:ids) and po.deleted_at is null
                    group by s.procurement_line_id
                ) b on b.procurement_line_id=l.id
                left join (select procurement_line_id,sum(quantity) qty from supplier_delivery_lines group by procurement_line_id) d
                on d.procurement_line_id=l.id where p.contract_line_id in (:ids) and p.deleted_at is null
                """;
        jdbc.query(sql, Map.of("ids", ids), rs -> {
            var a = result.computeIfAbsent(new Key(rs.getLong(1), rs.getLong(2)), k -> new Activity());
            a.planned = a.planned.add(rs.getBigDecimal(3));
            var requested = rs.getBigDecimal(4);
            var billed = rs.getBigDecimal(7);
            a.requested = a.requested.add(requested);
            a.awaitingInvoice = a.awaitingInvoice.add(requested.subtract(billed).max(BigDecimal.ZERO));
            a.billedBeyondRequest = a.billedBeyondRequest.add(billed.subtract(requested).max(BigDecimal.ZERO));
            a.ordered = a.ordered.add(rs.getBigDecimal(5));
            a.received = a.received.add(rs.getBigDecimal(6));
            a.awaitingPayment = a.awaitingPayment.add(rs.getBigDecimal(8));
            a.awaitingDelivery = a.awaitingDelivery.add(rs.getBigDecimal(9));
        });
        String coverageSql = "select contract_line_id,project_item_id,covered from rfq_demand_coverage where contract_line_id in (:ids)";
        jdbc.query(coverageSql, Map.of("ids", ids), rs -> {
            var a = result.computeIfAbsent(new Key(rs.getLong(1), rs.getLong(2)), k -> new Activity());
            var covered = rs.getBigDecimal(3);
            a.awaitingInvoice = a.awaitingInvoice.add(covered.subtract(a.requested).subtract(a.billedBeyondRequest).max(BigDecimal.ZERO));
            a.requested = covered;
        });
        return result;
    }

    private Map<Key, BigDecimal> sent(Set<Long> ids) {
        Map<Key, BigDecimal> result = new LinkedHashMap<>();
        String sql = """
                select h.contract_line_id,t.project_item_allocation_id,sum(t.quantity)
                from transfer_acts h join transfer_act_items t on t.transfer_act_id=h.id
                where h.contract_line_id in (:ids) and h.transferred=true and t.project_item_allocation_id is not null
                group by h.contract_line_id,t.project_item_allocation_id
                """;
        jdbc.query(sql, Map.of("ids", ids), rs -> {
            result.put(new Key(rs.getLong(1), rs.getLong(2)), rs.getBigDecimal(3));
        });
        return result;
    }

    private final ProjectItemRepository items;

    public ContractDemandService(
            ContractService contracts,
            ProjectItemRepository items,
            org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate jdbc,
            ru.yurch.engflow.repository.ContractLineRepository lines) {
        this.jdbc = jdbc;
        this.lines = lines;
        this.contracts = contracts;
        this.items = items;
    }

    public Demand forProject(Long projectId, Set<Long> contractIds, ContractStatus status) {
        var rows = contracts.forProject(projectId).stream().filter(l -> contractIds.contains(l.getContract().getId())).toList();
        if (rows.size() != contractIds.size()) {
            throw new IllegalArgumentException("Выберите договоры текущего проекта");
        }
        return calculate(rows, status);
    }

    public Demand forContract(Long projectId, Long contractId, ContractStatus status) {
        return calculate(contracts.details(projectId, contractId), status);
    }

    public Demand calculate(List<ContractLine> rows, ContractStatus status) {
        if (status != ContractStatus.DRAFT && status != ContractStatus.ACTIVE) {
            throw new IllegalArgumentException("Для расчёта выберите подготовку или действующие позиции");
        }
        Map<Long, ContractLine> selected = new LinkedHashMap<>();
        rows.stream().filter(l -> l.getStatus() == status).forEach(l -> selected.put(l.getId(), l));
        if (selected.isEmpty()) {
            return new Demand(0, List.of());
        }
        var activity = operations(selected.keySet());
        var transfers = sent(selected.keySet());
        var ids = selected.values().stream().map(l -> l.getProject().getId()).collect(Collectors.toSet());
        var byProject = items.findByProjectIdInOrderByIdAsc(ids).stream().collect(Collectors.groupingBy(i -> i.getProject().getId()));
        Map<Long, List<Contribution>> groups = new LinkedHashMap<>();
        Map<Long, ProjectItem> sources = new LinkedHashMap<>();
        for (var line : selected.values()) {
            for (var item : byProject.getOrDefault(line.getProject().getId(), List.of())) {
                Long catalogId = item.getCatalogItem().getId();
                sources.putIfAbsent(catalogId, item);
                groups.computeIfAbsent(catalogId, key -> new ArrayList<>()).add(
                        contribution(line, item, activity.getOrDefault(new Key(line.getId(), item.getId()), new Activity()), transfers));
            }
        }
        List<Product> products = new ArrayList<>();
        groups.forEach((id, parts) -> {
            var catalog = sources.get(id).getCatalogItem();
            var total = parts.stream().map(Contribution::required).reduce(BigDecimal.ZERO, BigDecimal::add);
            products.add(new Product(id, catalog.getDesignation(), catalog.getName(), catalog.getUnit(), total, List.copyOf(parts)));
        });
        return new Demand(selected.values().stream().mapToLong(ContractLine::getQuantity).sum(), List.copyOf(products));
    }

    private Contribution contribution(ContractLine line, ProjectItem item, Activity activity, Map<Key, BigDecimal> sent) {

        var allocations = item.getAllocations().stream()
                .map(a -> allocation(a, line, sent.getOrDefault(new Key(line.getId(), a.getId()), BigDecimal.ZERO))).toList();
        var perUnit = item.getRequiredQuantity();
        var required = required(perUnit, line);
        var transferred = allocations.stream().map(Allocation::transferred).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Contribution(line.getContract().getId(), line.getContract().getNumber(), line.getId(), line.getProject().getId(),
                line.getProject().getDesignation(), item.getId(), line.getQuantity(), perUnit, required, allocations,
                activity.balance(required, transferred), activity.flow(required, allocations, transferred));
    }

    private Allocation allocation(ProjectItemAllocation row, ContractLine line, BigDecimal sent) {
        var section = row.getProjectAssembly();
        var sub = row.getProjectSubsection();
        return new Allocation(row.getId(), section == null ? null : section.getId(), section == null ? null : section.getName(),
                sub == null ? null : sub.getId(), sub == null ? null : sub.getDesignation(), row.getAppliesFor(),
                row.getQuantity(), required(row.getQuantity(), line), sent);
    }
}
