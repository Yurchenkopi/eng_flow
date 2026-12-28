package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.model.ProjectStatus;
import ru.yurch.engflow.service.Dashboard.Category;
import ru.yurch.engflow.service.Dashboard.Issue;
import ru.yurch.engflow.service.Dashboard.ProjectRow;

@Service
public class DashboardService {

    private record Scope(long line, long item) {
    }

    private static final String LINES = """
            select p.contract_line_id,l.project_item_id, p.id, p.project_id, p.sequence_number, o.name supplier,
                   concat(pr.designation,' · № ',ct.number) project,
                coalesce(c.designation,c.name) product, u.name unit, l.requested_quantity,
                   coalesce(i.ordered,0) ordered, coalesce(i.dated,0) dated,
                   i.deadline, coalesce(d.received,0) received, d.last_receipt
            from procurement_lines l join procurements p on p.id=l.procurement_id
            join contract_lines cl on cl.id=p.contract_line_id and cl.status='ACTIVE'
            join contracts ct on ct.id=cl.contract_id
            join projects pr on pr.id=p.project_id join organizations o on o.id=p.supplier_id
            join project_items pi on pi.id=l.project_item_id join catalog_items c on c.id=pi.catalog_item_id
            join measurement_units u on u.id=c.measurement_unit_id
            left join (select il.procurement_line_id,
                sum(case when i.payment_submitted_date is not null then il.quantity else 0 end) ordered,
                sum(case when i.paid_date is not null and il.planned_delivery_date < ?
                    then il.quantity-coalesce(r.qty,0) else 0 end) dated,
                min(case when i.paid_date is not null and il.planned_delivery_date < ? and il.quantity>coalesce(r.qty,0)
                    then il.planned_delivery_date end) deadline
                from supplier_invoice_lines il join supplier_invoices i on i.id=il.supplier_invoice_id
                left join (select supplier_invoice_line_id,sum(quantity) qty from supplier_delivery_lines
                    group by supplier_invoice_line_id) r on r.supplier_invoice_line_id=il.id
                group by il.procurement_line_id) i on i.procurement_line_id=l.id
            left join (select dl.procurement_line_id, sum(dl.quantity) received, max(d.received_date) last_receipt
                from supplier_delivery_lines dl join supplier_deliveries d on d.id=dl.supplier_delivery_id
                group by dl.procurement_line_id) d on d.procurement_line_id=l.id
            where p.deleted_at is null and pr.status in ('DESIGN','PRODUCTION')
            order by p.id,l.id
            """;
    private static final String ITEMS = """
            select cl.id contract_line_id,ct.number contract_number,p.id,p.designation,p.name,p.status,i.id item_id,
                coalesce(c.designation,c.name) product,coalesce(max(v.covered),0) requested,
                   u.name unit,i.created_at, coalesce(sum(a.quantity),0)*cl.quantity required_qty,
                   coalesce(sum(case when a.project_subsection_id is not null then a.quantity else 0 end),0)*cl.quantity detailed,
                   coalesce(sum(t.transferred),0) transferred
            from projects p left join contract_lines cl on cl.project_id=p.id and cl.status='ACTIVE'
            left join contracts ct on ct.id=cl.contract_id left join project_items i on i.project_id=cl.project_id
            left join rfq_demand_coverage v on v.contract_line_id=cl.id and v.project_item_id=i.id
            left join catalog_items c on c.id=i.catalog_item_id
            left join measurement_units u on u.id=c.measurement_unit_id
            left join project_item_allocations a on a.project_item_id=i.id
            left join (select act.contract_line_id,ai.project_item_allocation_id,sum(ai.quantity) transferred
                from transfer_act_items ai join transfer_acts act on act.id=ai.transfer_act_id
                where act.transferred=true group by act.contract_line_id,ai.project_item_allocation_id) t
                on t.project_item_allocation_id=a.id and t.contract_line_id=cl.id
            where p.status in ('DESIGN','PRODUCTION')
            group by p.id,p.designation,p.name,p.status,cl.id,ct.number,cl.quantity,i.id,c.designation,c.name,u.name,i.created_at
            order by p.designation,i.id
            """;
    // Aggregate allocations and receipts independently before joining them to a
    // contract-line/item pair.
    private static final String REGISTER_COVERAGE = """
            select p.id project_id,p.status project_status,cl.id line_id,cl.status line_status,i.id item_id,
                   coalesce(a.norm,0)*cl.quantity required_qty,coalesce(r.received,0) received
            from projects p
            left join contract_lines cl on cl.project_id=p.id and cl.status in ('ACTIVE','COMPLETED')
            left join project_items i on i.project_id=cl.project_id
            left join (select a.project_item_id,sum(a.quantity) norm from project_item_allocations a
                join project_items pi on pi.id=a.project_item_id where pi.project_id in (:projects)
                group by a.project_item_id) a on a.project_item_id=i.id
            left join (select po.contract_line_id,l.project_item_id,sum(dl.quantity) received
                from supplier_delivery_lines dl join procurement_lines l on l.id=dl.procurement_line_id
                join procurements po on po.id=l.procurement_id where po.deleted_at is null and po.project_id in (:projects)
                group by po.contract_line_id,l.project_item_id) r on r.contract_line_id=cl.id and r.project_item_id=i.id
            where p.id in (:projects)
            """;

    public record Coverage(int items, Long percent) {
    }

    public record RegistryCoverage(Map<Long, Coverage> projects, Map<Long, Coverage> contractLines) {
    }

    private static final String INVOICES = """
            select i.id,i.invoice_number,i.invoice_date,i.payment_submitted_date,o.name,links.designation
            from supplier_invoices i join organizations o on o.id=i.supplier_id
            left join (select distinct il.supplier_invoice_id,p.designation
                from supplier_invoice_lines il join procurement_lines l on l.id=il.procurement_line_id
                join procurements pr on pr.id=l.procurement_id join projects p on p.id=pr.project_id) links
                on links.supplier_invoice_id=i.id
            where i.paid_date is null order by i.id,links.designation
            """;

    private final JdbcTemplate jdbc;
    private final ru.yurch.engflow.security.CurrentUserService current;

    public DashboardService(JdbcTemplate jdbc, ru.yurch.engflow.security.CurrentUserService current) {
        this.current = current;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dashboard load(Category filter, int requestedPage) {
        return load(filter, requestedPage, false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dashboard load(Category filter, int requestedPage, boolean mine) {
        Long mineUser = mine ? current.require().id() : null;
        LocalDate today = LocalDate.now();
        List<Issue> issues = new ArrayList<>();
        var projects = readProjects(mineUser, today, issues);
        readInvoices(issues, mineUser);
        Map<Category, Long> counts = new EnumMap<>(Category.class);
        for (Category category : Category.values()) {
            counts.put(category, 0L);
        }
        issues.forEach(issue -> counts.merge(issue.category(), 1L, Long::sum));
        List<Issue> selected = issues.stream().filter(issue -> filter == null || issue.category() == filter)
                .sorted(Comparator.comparing(Issue::category).thenComparing(Issue::date).thenComparing(Issue::subject)).toList();
        int pageSize = current.settings().pageSize();
        int pages = Math.max(1, (selected.size() + pageSize - 1) / pageSize);
        int page = Math.max(1, Math.min(requestedPage, pages));
        return new Dashboard(projects, counts,
                selected.subList((page - 1) * pageSize, Math.min(page * pageSize, selected.size())), page, pages);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ProjectRow> projectCoverage(boolean mine) {
        return readProjects(mine ? current.require().id() : null, LocalDate.now(), new ArrayList<>());
    }

    @Transactional(readOnly = true)
    public RegistryCoverage registryCoverage(Collection<Long> projectIds) {
        if (projectIds.isEmpty()) {
            return new RegistryCoverage(Map.of(), Map.of());
        }
        Map<Long, CoverageTally> projectTallies = new HashMap<>();
        Map<Long, CoverageTally> lineTallies = new HashMap<>();
        new NamedParameterJdbcTemplate(jdbc).query(REGISTER_COVERAGE, Map.of("projects", projectIds), (RowCallbackHandler) row -> {
            boolean activeProject = !"COMPLETED".equals(row.getString("project_status"));
            var project = activeProject ? projectTallies.computeIfAbsent(row.getLong("project_id"), ignored -> new CoverageTally()) : null;
            if (row.getObject("line_id") == null) {
                return;
            }
            var line = lineTallies.computeIfAbsent(row.getLong("line_id"), ignored -> new CoverageTally());
            if (row.getObject("item_id") != null) {
                var required = row.getBigDecimal("required_qty");
                var received = row.getBigDecimal("received");
                line.add(required, received);
                if (project != null && "ACTIVE".equals(row.getString("line_status"))) {
                    project.add(required, received);
                }
            }
        });
        return new RegistryCoverage(results(projectTallies, false), results(lineTallies, true));
    }

    private static Map<Long, Coverage> results(Map<Long, CoverageTally> tallies, boolean distinguishNoDemand) {
        Map<Long, Coverage> result = new HashMap<>();
        tallies.forEach(
                (id, tally) -> result.put(id, new Coverage(tally.items, distinguishNoDemand && !tally.hasDemand ? null : tally.percent())));
        return Map.copyOf(result);
    }

    private List<ProjectRow> readProjects(Long mineUser, LocalDate today, List<Issue> issues) {
        Map<Scope, Quantities> quantities = new HashMap<>();
        String lineSql = mineUser == null
                ? LINES
                : LINES.replace("order by p.id", "and exists (select 1 from project_responsible_engineers pre"
                        + " where pre.project_id=pr.id and pre.app_user_id=?) order by p.id");
        Object[] lineArgs = mineUser == null
                ? new Object[]{today, today}
                : new Object[]{today, today, mineUser};
        jdbc.query(lineSql, (RowCallbackHandler) row -> readLine(row, today, quantities, issues), lineArgs);
        Map<Long, ProjectSummary> projects = new LinkedHashMap<>();
        String itemSql = mineUser == null
                ? ITEMS
                : ITEMS.replace("group by p.id", "and exists (select 1 from project_responsible_engineers pre"
                        + " where pre.project_id=p.id and pre.app_user_id=?) group by p.id");
        Object[] scopeArgs = mineUser == null ? new Object[]{} : new Object[]{mineUser};
        jdbc.query(itemSql, (RowCallbackHandler) row -> {
            long id = row.getLong("id");
            ProjectSummary project = projects.get(id);
            if (project == null) {
                project = new ProjectSummary(row);
                projects.put(id, project);
            }
            if (row.getObject("item_id") != null) {
                long item = row.getLong("item_id");
                project.add(row, quantities.getOrDefault(new Scope(row.getLong("contract_line_id"), item), new Quantities()), issues);
            }
        }, scopeArgs);
        return projects.values().stream().map(ProjectSummary::row).toList();
    }

    private void readInvoices(List<Issue> issues, Long mineUser) {
        String sql = mineUser == null
                ? INVOICES
                : INVOICES.replace("order by i.id",
                        "and exists(select 1 from supplier_invoice_lines il join procurement_lines pl on pl.id=il.procurement_line_id"
                                + " join procurements pr on pr.id=pl.procurement_id"
                                + " join project_responsible_engineers pre on pre.project_id=pr.project_id"
                                + " where il.supplier_invoice_id=i.id and pre.app_user_id=?) order by i.id");
        Object[] args = mineUser == null ? new Object[]{} : new Object[]{mineUser};
        jdbc.query(sql, rows -> {
            boolean more = rows.next();
            while (more) {
                long id = rows.getLong("id");
                String subject = "Счёт № " + rows.getString("invoice_number");
                boolean submitted = rows.getDate("payment_submitted_date") != null;
                LocalDate date = rows.getDate(submitted ? "payment_submitted_date" : "invoice_date").toLocalDate();
                String supplier = rows.getString("name");
                List<String> projects = new ArrayList<>();
                do {
                    if (rows.getString("designation") != null) {
                        projects.add(rows.getString("designation"));
                    }
                    more = rows.next();
                } while (more && rows.getLong("id") == id);
                issues.add(new Issue(submitted ? Category.UNPAID : Category.PAYMENT, String.join(", ", projects), supplier, subject, date,
                        submitted ? "Передано, не оплачено" : "Ожидает передачи на оплату", "/invoices/" + id));
            }
            return null;
        }, args);
    }

    private static void readLine(
            ResultSet row,
            LocalDate today,
            Map<Scope, Quantities> quantities,
            List<Issue> issues) throws SQLException {
        Quantities q = quantities.computeIfAbsent(new Scope(row.getLong("contract_line_id"), row.getLong("project_item_id")),
                ignored -> new Quantities());
        BigDecimal planned = row.getBigDecimal("requested_quantity");
        BigDecimal received = row.getBigDecimal("received");
        q.planned = q.planned.add(planned);
        q.ordered = q.ordered.add(row.getBigDecimal("ordered"));
        q.received = q.received.add(received);
        if (row.getDate("last_receipt") != null) {
            LocalDate date = row.getDate("last_receipt").toLocalDate();
            if (q.lastReceipt == null || q.lastReceipt.isBefore(date)) {
                q.lastReceipt = date;
            }
            q.suppliers.add(row.getString("supplier"));
        }
        String project = row.getString("project");
        String supplier = row.getString("supplier");
        long id = row.getLong("id");
        String path = "/projects/" + row.getLong("project_id") + "/procurements/" + id;

        BigDecimal overdue = row.getBigDecimal("dated");
        if (overdue.signum() > 0) {
            LocalDate deadline = row.getDate("deadline").toLocalDate();
            issues.add(new Issue(Category.OVERDUE, project, supplier, row.getString("product"), deadline,
                    "Просрочка " + ChronoUnit.DAYS.between(deadline, today) + " дн., недопоставка " + number(overdue)
                            + " " + row.getString("unit"),
                    path));
        }
    }

    private static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static class Quantities {

        private BigDecimal planned = BigDecimal.ZERO;
        private BigDecimal ordered = BigDecimal.ZERO;
        private BigDecimal received = BigDecimal.ZERO;
        private LocalDate lastReceipt;
        private final Set<String> suppliers = new TreeSet<>();
    }

    // Both dashboard and register use the mean capped fulfillment ratio of the
    // individual demand rows.
    private static class CoverageTally {

        private int items;
        private BigDecimal coverage = BigDecimal.ZERO;
        private boolean hasDemand;

        void add(BigDecimal required, BigDecimal received) {
            items++;
            if (required.signum() > 0) {
                hasDemand = true;
                coverage = coverage.add(received.min(required).divide(required, MathContext.DECIMAL128));
            }
        }

        long percent() {
            return items == 0 ? 0 : Math.round(100 * coverage.doubleValue() / items);
        }
    }

    private static class ProjectSummary {

        private final long id;
        private final String designation;
        private final String name;
        private final ProjectStatus status;
        private final Map<ProcurementStatus, Integer> states = new EnumMap<>(ProcurementStatus.class);
        private final CoverageTally tally = new CoverageTally();

        ProjectSummary(ResultSet row) throws SQLException {
            id = row.getLong("id");
            designation = row.getString("designation");
            name = row.getString("name");
            status = ProjectStatus.valueOf(row.getString("status"));
        }

        void add(ResultSet row, Quantities q, List<Issue> issues) throws SQLException {
            BigDecimal required = row.getBigDecimal("required_qty");
            tally.add(required, q.received);
            ProcurementProgress progress = ProcurementService.progress(required, q.planned, row.getBigDecimal("requested"),
                    q.ordered, q.received);
            states.merge(progress.status(), 1, Integer::sum);
            String product = row.getString("product") + " · № " + row.getString("contract_number");
            String path = "/projects/" + id + "/configuration?contractLineId=" + row.getLong("contract_line_id");
            BigDecimal missing = required.subtract(q.ordered).max(BigDecimal.ZERO);
            if (missing.signum() > 0) {
                issues.add(new Issue(Category.DEMAND, designation, "", product, row.getDate("created_at").toLocalDate(),
                        "Осталось заказать: " + number(missing) + " " + row.getString("unit"), path));
            }
            BigDecimal available = q.received.min(required).subtract(required.subtract(row.getBigDecimal("detailed")))
                    .subtract(row.getBigDecimal("transferred"));
            if (available.signum() > 0) {
                issues.add(new Issue(Category.WORKSHOP, designation, String.join(", ", q.suppliers), product, q.lastReceipt,
                        "Можно передать в цех не менее " + number(available) + " " + row.getString("unit"), path));
            }
        }

        ProjectRow row() {
            return new ProjectRow(id, designation, name, status, tally.items, tally.percent(), states);
        }
    }
}
