package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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

    private static final int PAGE_SIZE = 25;
    private static final String LINES = """
            select l.project_item_id, p.id, p.project_id, p.sequence_number, p.rfq_sent_at, o.name supplier,
                   pr.designation project, coalesce(c.designation,c.name) product, u.name unit, l.requested_quantity,
                   coalesce(i.covered,0) covered, coalesce(i.ordered,0) ordered, coalesce(i.dated,0) dated,
                   i.deadline, coalesce(d.received,0) received, d.last_receipt
            from procurement_lines l join procurements p on p.id=l.procurement_id
            join projects pr on pr.id=p.project_id join organizations o on o.id=p.supplier_id
            join project_items pi on pi.id=l.project_item_id join catalog_items c on c.id=pi.catalog_item_id
            join measurement_units u on u.id=c.measurement_unit_id
            left join (select il.procurement_line_id, sum(il.quantity) covered,
                sum(case when i.payment_submitted_date is not null then il.quantity else 0 end) ordered,
                sum(case when i.payment_submitted_date is not null and il.planned_delivery_date < ?
                    then il.quantity else 0 end) dated,
                max(case when i.payment_submitted_date is not null and il.planned_delivery_date < ?
                    then il.planned_delivery_date end) deadline
                from supplier_invoice_lines il join supplier_invoices i on i.id=il.supplier_invoice_id
                group by il.procurement_line_id) i on i.procurement_line_id=l.id
            left join (select dl.procurement_line_id, sum(dl.quantity) received, max(d.received_date) last_receipt
                from supplier_delivery_lines dl join supplier_deliveries d on d.id=dl.supplier_delivery_id
                group by dl.procurement_line_id) d on d.procurement_line_id=l.id
            where p.deleted_at is null and pr.status in ('DESIGN','PRODUCTION')
            order by p.id,l.id
            """;
    private static final String ITEMS = """
            select p.id,p.designation,p.name,p.status,i.id item_id, coalesce(c.designation,c.name) product,
                   u.name unit,i.created_at, coalesce(sum(a.quantity),0) required_qty,
                   coalesce(sum(case when a.project_subsection_id is not null then a.quantity else 0 end),0) detailed,
                   coalesce(sum(t.transferred),0) transferred
            from projects p left join project_items i on i.project_id=p.id
            left join catalog_items c on c.id=i.catalog_item_id
            left join measurement_units u on u.id=c.measurement_unit_id
            left join project_item_allocations a on a.project_item_id=i.id
            left join (select ai.project_item_allocation_id,sum(ai.quantity) transferred
                from transfer_act_items ai join transfer_acts act on act.id=ai.transfer_act_id
                where act.transferred=true group by ai.project_item_allocation_id) t on t.project_item_allocation_id=a.id
            where p.status in ('DESIGN','PRODUCTION')
            group by p.id,p.designation,p.name,p.status,i.id,c.designation,c.name,u.name,i.created_at
            order by p.designation,i.id
            """;
    private static final String INVOICES = """
            select i.id,i.invoice_number,i.invoice_date,o.name,links.designation
            from supplier_invoices i join organizations o on o.id=i.supplier_id
            left join (select distinct il.supplier_invoice_id,p.designation
                from supplier_invoice_lines il join procurement_lines l on l.id=il.procurement_line_id
                join procurements pr on pr.id=l.procurement_id join projects p on p.id=pr.project_id) links
                on links.supplier_invoice_id=i.id
            where i.payment_submitted_date is null order by i.id,links.designation
            """;

    private final JdbcTemplate jdbc;

    public DashboardService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dashboard load(Category filter, int requestedPage) {
        LocalDate today = LocalDate.now();
        List<Issue> issues = new ArrayList<>();
        Map<Long, Quantities> quantities = new HashMap<>();
        Map<Long, Issue> requests = new LinkedHashMap<>();
        jdbc.query(LINES, (RowCallbackHandler) row -> readLine(row, today, quantities, requests, issues), today, today);
        issues.addAll(requests.values());
        Map<Long, ProjectSummary> projects = new LinkedHashMap<>();
        jdbc.query(ITEMS, (RowCallbackHandler) row -> {
            long id = row.getLong("id");
            ProjectSummary project = projects.get(id);
            if (project == null) {
                project = new ProjectSummary(row);
                projects.put(id, project);
            }
            if (row.getObject("item_id") != null) {
                long item = row.getLong("item_id");
                project.add(row, quantities.getOrDefault(item, new Quantities()), issues);
            }
        });
        readInvoices(issues);
        Map<Category, Long> counts = new EnumMap<>(Category.class);
        for (Category category : Category.values()) {
            counts.put(category, 0L);
        }
        issues.forEach(issue -> counts.merge(issue.category(), 1L, Long::sum));
        List<Issue> selected = issues.stream().filter(issue -> filter == null || issue.category() == filter)
                .sorted(Comparator.comparing(Issue::category).thenComparing(Issue::date).thenComparing(Issue::subject)).toList();
        int pages = Math.max(1, (selected.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requestedPage, pages));
        return new Dashboard(projects.values().stream().map(ProjectSummary::row).toList(), counts,
                selected.subList((page - 1) * PAGE_SIZE, Math.min(page * PAGE_SIZE, selected.size())), page, pages);
    }

    private void readInvoices(List<Issue> issues) {
        jdbc.query(INVOICES, rows -> {
            boolean more = rows.next();
            while (more) {
                long id = rows.getLong("id");
                String subject = "Счёт № " + rows.getString("invoice_number");
                LocalDate date = rows.getDate("invoice_date").toLocalDate();
                String supplier = rows.getString("name");
                List<String> projects = new ArrayList<>();
                do {
                    if (rows.getString("designation") != null) {
                        projects.add(rows.getString("designation"));
                    }
                    more = rows.next();
                } while (more && rows.getLong("id") == id);
                issues.add(new Issue(Category.PAYMENT, String.join(", ", projects), supplier, subject, date,
                        "Ожидает передачи на оплату", "/invoices/" + id));
            }
            return null;
        });
    }

    private static void readLine(
            ResultSet row,
            LocalDate today,
            Map<Long, Quantities> quantities,
            Map<Long, Issue> requests,
            List<Issue> issues) throws SQLException {
        Quantities q = quantities.computeIfAbsent(row.getLong("project_item_id"), ignored -> new Quantities());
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
        if (row.getDate("rfq_sent_at") != null) {
            q.sent = q.sent.add(planned);
            if (planned.compareTo(row.getBigDecimal("covered")) > 0) {
                requests.putIfAbsent(id, new Issue(Category.REQUEST, project, supplier, "Запрос № " + row.getInt("sequence_number"),
                        row.getDate("rfq_sent_at").toLocalDate(), "Запрошенный объём частично или полностью не покрыт счетами", path));
            }
        }
        BigDecimal overdue = row.getBigDecimal("dated").subtract(received);
        if (overdue.signum() > 0) {
            LocalDate deadline = row.getDate("deadline").toLocalDate();
            issues.add(new Issue(Category.OVERDUE, project, supplier, row.getString("product"), deadline,
                    "Просрочка от " + ChronoUnit.DAYS.between(deadline, today) + " дн., недопоставка от " + number(overdue)
                            + " " + row.getString("unit"),
                    path));
        }
    }

    private static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static class Quantities {

        private BigDecimal planned = BigDecimal.ZERO;
        private BigDecimal sent = BigDecimal.ZERO;
        private BigDecimal ordered = BigDecimal.ZERO;
        private BigDecimal received = BigDecimal.ZERO;
        private LocalDate lastReceipt;
        private final Set<String> suppliers = new TreeSet<>();
    }

    private static class ProjectSummary {

        private final long id;
        private final String designation;
        private final String name;
        private final ProjectStatus status;
        private final Map<ProcurementStatus, Integer> states = new EnumMap<>(ProcurementStatus.class);
        private int items;
        private BigDecimal coverage = BigDecimal.ZERO;

        ProjectSummary(ResultSet row) throws SQLException {
            id = row.getLong("id");
            designation = row.getString("designation");
            name = row.getString("name");
            status = ProjectStatus.valueOf(row.getString("status"));
        }

        void add(ResultSet row, Quantities q, List<Issue> issues) throws SQLException {
            items++;
            BigDecimal required = row.getBigDecimal("required_qty");
            ProcurementProgress progress = ProcurementService.progress(required, q.planned, q.sent, q.ordered, q.received);
            states.merge(progress.status(), 1, Integer::sum);
            if (required.signum() > 0) {
                coverage = coverage.add(q.received.min(required).divide(required, MathContext.DECIMAL128));
            }
            String product = row.getString("product");
            String path = "/projects/" + id + "/items/" + row.getLong("item_id") + "/edit";
            BigDecimal missing = required.subtract(q.planned);
            if (missing.signum() > 0) {
                issues.add(new Issue(Category.DEMAND, designation, "", product, row.getDate("created_at").toLocalDate(),
                        "Осталось включить в закупку: " + number(missing) + " " + row.getString("unit"), path));
            }
            BigDecimal available = q.received.min(required).subtract(required.subtract(row.getBigDecimal("detailed")))
                    .subtract(row.getBigDecimal("transferred"));
            if (available.signum() > 0) {
                issues.add(new Issue(Category.WORKSHOP, designation, String.join(", ", q.suppliers), product, q.lastReceipt,
                        "Можно передать в цех не менее " + number(available) + " " + row.getString("unit"), path));
            }
        }

        ProjectRow row() {
            return new ProjectRow(id, designation, name, status, items,
                    items == 0 ? 0 : Math.round(100 * coverage.doubleValue() / items), states);
        }
    }
}
