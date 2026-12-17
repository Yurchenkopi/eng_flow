package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AccountingService {

    private static final int PAGE_SIZE = 25;
    private static final String SQL = """
            select i.id,i.invoice_number,i.invoice_date,i.currency_code,i.payment_submitted_date,i.payment_submitted_by_name,
                   i.paid_date,i.payment_confirmed_by_name,i.file_storage_name,o.name,o.short_name,
                   a.*,p.designation
            from supplier_invoices i join organizations o on o.id=i.supplier_id
            left join (
              select l.supplier_invoice_id,l.procurement_line_id,l.quantity,l.unit_price,l.planned_delivery_date,l.delivery_term_type,
                     sum(l.quantity) over(partition by l.procurement_line_id) ordered_qty,coalesce(r.received,0) received_qty
              from supplier_invoice_lines l join supplier_invoices s on s.id=l.supplier_invoice_id
              left join (select procurement_line_id,sum(quantity) received from supplier_delivery_lines group by procurement_line_id) r
                on r.procurement_line_id=l.procurement_line_id
              where s.payment_submitted_date is not null
            ) a on a.supplier_invoice_id=i.id
            left join procurement_lines pl on pl.id=a.procurement_line_id
            left join procurements pr on pr.id=pl.procurement_id left join projects p on p.id=pr.project_id
            where i.payment_submitted_date is not null
            """;
    private final JdbcTemplate jdbc;

    public AccountingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public enum Delivery {

        WAITING("Ожидается поставка"), OVERDUE("Просрочено"), RECEIVED("Получено"), UNCERTAIN("Требует уточнения");

        private final String label;

        Delivery(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public enum Category {

        ALL("Все счета"), DUE("К оплате"), WAITING("Ожидается поставка"), OVERDUE("Просрочено"), COMPLETED("Завершенные");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        static Category of(LocalDate paid, Delivery delivery) {
            if (paid == null) {
                return DUE;
            }
            return switch (delivery) {
                case OVERDUE -> OVERDUE;
                case RECEIVED -> COMPLETED;
                case WAITING, UNCERTAIN -> WAITING;
            };
        }
    }

    public record Filter(String query, Category category, LocalDate from, LocalDate to, boolean oldestFirst, int page) {
    }

    public record Desk(List<Row> rows, java.util.Map<Category, Integer> counts, int page, int pages, int total,
            boolean hasActions) {

        public int count(Category category) {
            return counts.get(category);
        }
    }

    public record Row(long id, String number, String supplier, LocalDate date, String projects, BigDecimal total, int missing,
            String currency,
            LocalDate submitted, String sender, LocalDate paid, String author, boolean file, Delivery delivery, String dates,
            boolean preliminaryOverdue, boolean uncertain, boolean partial) {
    }

    public Desk load(Filter filter) {
        String direction = filter.oldestFirst() ? " asc" : " desc";
        String sql = SQL + " order by case when i.paid_date is null then 0 else 1 end,"
                + "i.payment_submitted_date" + direction + ",i.id" + direction + ",p.designation";
        LocalDate today = LocalDate.now();
        String query = filter.query().strip().toLowerCase(Locale.ROOT);
        return jdbc.query(sql.toString(), rs -> {
            List<Row> matches = new ArrayList<>(PAGE_SIZE);
            int requested = Math.max(1, filter.page());
            int matched = 0;
            var counts = new java.util.EnumMap<Category, Integer>(Category.class);
            for (Category category : Category.values()) {
                counts.put(category, 0);
            }
            boolean more = rs.next();
            while (more) {
                long id = rs.getLong("id");
                String number = rs.getString("invoice_number");
                String supplier = rs.getString("short_name");
                String name = rs.getString("name");
                if (supplier == null || supplier.isBlank()) {
                    supplier = name;
                }
                LocalDate paid = rs.getObject("paid_date", LocalDate.class);
                LocalDate submitted = rs.getObject("payment_submitted_date", LocalDate.class);
                LocalDate date = rs.getObject("invoice_date", LocalDate.class);
                String sender = rs.getString("payment_submitted_by_name");
                String author = rs.getString("payment_confirmed_by_name");
                String currency = rs.getString("currency_code");
                boolean file = rs.getString("file_storage_name") != null;
                var projects = new java.util.LinkedHashSet<String>();
                var supply = new Supply();
                BigDecimal total = BigDecimal.ZERO;
                int missing = 0;
                do {
                    if (rs.getString("designation") != null) {
                        projects.add(rs.getString("designation"));
                    }
                    BigDecimal quantity = rs.getBigDecimal("quantity");
                    if (quantity != null) {
                        BigDecimal price = rs.getBigDecimal("unit_price");
                        if (price == null) {
                            missing++;
                        } else {
                            total = total.add(quantity.multiply(price));
                        }
                        supply.add(quantity, rs.getBigDecimal("ordered_qty"), rs.getBigDecimal("received_qty"),
                                rs.getObject("planned_delivery_date", LocalDate.class),
                                paid == null && !"FIXED_DATE".equals(rs.getString("delivery_term_type")), today);
                    }
                    more = rs.next();
                } while (more && rs.getLong("id") == id);
                String codes = String.join(", ", projects);
                Delivery state = supply.state();
                Category category = Category.of(paid, state);
                counts.merge(Category.ALL, 1, Integer::sum);
                counts.merge(category, 1, Integer::sum);
                if (filter.category() != Category.ALL && filter.category() != category
                        || filter.from() != null && submitted.isBefore(filter.from())
                        || filter.to() != null && submitted.isAfter(filter.to())
                        || !(number + " " + supplier + " " + name + " " + codes).toLowerCase(Locale.ROOT).contains(query)) {
                    continue;
                }
                // Keep the last available page if the requested page is beyond the result.
                int currentPage = matched / PAGE_SIZE + 1;
                matched++;
                if (currentPage > requested) {
                    continue;
                }
                if (matches.size() == PAGE_SIZE) {
                    matches.clear();
                }
                matches.add(new Row(id, number, supplier, date, codes, total, missing, currency, submitted, sender, paid, author, file,
                        state, supply.dates(), supply.estimateLate, supply.uncertain, supply.partial));
            }
            int pages = Math.max(1, (matched + PAGE_SIZE - 1) / PAGE_SIZE);
            return new Desk(List.copyOf(matches), java.util.Map.copyOf(counts), Math.min(requested, pages), pages, matched,
                    matches.stream().anyMatch(row -> row.file() || row.paid() == null));
        });
    }

    static class Supply {

        private LocalDate first;
        private LocalDate last;
        private boolean estimated;
        private boolean noDate;
        private boolean hasLines;
        private boolean incomplete;
        private boolean uncertain;
        private boolean late;
        private boolean estimateLate;
        private boolean partial;

        void add(BigDecimal quantity, BigDecimal ordered, BigDecimal received, LocalDate date, boolean estimate, LocalDate today) {
            hasLines = true;
            if (date == null) {
                noDate = true;
            } else {
                estimated |= estimate;
                if (first == null || date.isBefore(first)) {
                    first = date;
                }
                if (last == null || date.isAfter(last)) {
                    last = date;
                }
            }
            if (received.compareTo(ordered) >= 0) {
                partial = true;
                return;
            }
            // Even assigning the entire receipt to this invoice cannot close a line larger
            // than that receipt.
            uncertain |= received.signum() > 0 && ordered.compareTo(quantity) > 0;
            if (received.compareTo(quantity) >= 0) {
                uncertain = true;
                return;
            }
            incomplete = true;
            partial |= received.signum() > 0 && ordered.compareTo(quantity) == 0;
            if (date != null && date.isBefore(today)) {
                late |= !estimate;
                estimateLate |= estimate;
            }
        }

        Delivery state() {
            if (late) {
                return Delivery.OVERDUE;
            }
            if (incomplete) {
                return Delivery.WAITING;
            }
            return !hasLines || uncertain ? Delivery.UNCERTAIN : Delivery.RECEIVED;
        }

        String dates() {
            if (!hasLines) {
                return "Нет позиций";
            }
            return deliveryDates(first, last, estimated, noDate);
        }
    }

    static String deliveryDates(LocalDate first, LocalDate last, boolean estimated, boolean noDate) {
        if (first == null) {
            return "Срок не задан";
        }
        var format = DateTimeFormatter.ofPattern("dd.MM.yyyy");
        return first.format(format) + (first.equals(last) ? "" : " – " + last.format(format))
                + (estimated ? " · предв." : "") + (noDate ? " · часть без срока" : "");
    }
}
