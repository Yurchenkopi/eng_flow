package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.security.CurrentUserService;

/**
 * Working RFQ quantities, independent of immutable letters. Writers hold the
 * procurement header lock.
 */
@Service
public class ProcurementRequestState {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(ZoneId.systemDefault());
    private final JdbcTemplate db;
    private final CurrentUserService users;

    public ProcurementRequestState(JdbcTemplate db, CurrentUserService users) {
        this.db = db;
        this.users = users;
    }

    public record Summary(boolean any, boolean full, boolean partial, boolean empty, String info) {
    }

    public Summary summary(long id) {
        var summary = summaries(List.of(id)).get(id);
        if (summary == null) {
            throw new IllegalArgumentException("Закупка не найдена");
        }
        return summary;
    }

    /**
     * Fetch the same current state for a page of purchases without loading
     * individual letter histories.
     */
    public Map<Long, Summary> summaries(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Summary> result = new LinkedHashMap<>();
        new NamedParameterJdbcTemplate(db).query("""
                select p.id,coalesce(l.total,0) total,coalesce(l.active,0) active,coalesce(l.complete,0) complete,
                  e.kind,e.occurred_at,e.actor_name,
                  exists(select 1 from supplier_invoice_lines b join supplier_invoices i on i.id=b.supplier_invoice_id
                    join procurement_lines pl on pl.id=b.procurement_line_id where pl.procurement_id=p.id
                    and (i.payment_submitted_date is not null or i.paid_date is not null)) submitted
                from procurements p
                left join (select procurement_id,count(*) total,count(case when rfq_covered>0 then 1 end) active,
                    count(case when rfq_covered>=requested_quantity then 1 end) complete from procurement_lines
                    where procurement_id in (:ids) group by procurement_id) l on l.procurement_id=p.id
                left join procurement_rfq_events e on e.id=(select last_event.id from procurement_rfq_events last_event
                    where last_event.procurement_id=p.id order by last_event.occurred_at desc,last_event.id desc limit 1)
                where p.id in (:ids)
                """, Map.of("ids", ids), (RowCallbackHandler) rs -> result.put(rs.getLong("id"), describe(rs)));
        return result;
    }

    private static Summary describe(ResultSet rs) throws SQLException {
        boolean any = rs.getInt("active") > 0;
        int total = rs.getInt("total");
        boolean full = total > 0 && rs.getInt("complete") == total;
        String kind = rs.getString("kind");
        String info;
        if (kind == null) {
            info = rs.getBoolean("submitted") ? "Закупка без предварительного запроса" : "Запрос ещё не отправлен";
        } else {
            String action = switch (kind) {
                case "EMAIL" -> "Отправлено по email";
                case "CANCEL" -> "Отметка отменена";
                default -> "Отмечено вручную";
            };
            String name = rs.getString("actor_name");
            String prefix = any && !full
                    ? "Запрошена часть текущего состава. "
                    : !any && !"CANCEL".equals(kind) ? "Текущий состав не запрошен. " : "";
            info = prefix + action + " " + DATE.format(rs.getTimestamp("occurred_at").toInstant())
                    + (name == null || name.isBlank() ? "" : " · " + name);
        }
        return new Summary(any, full, any && !full, total == 0, info);
    }

    void markCurrent(long id) {
        var actor = users.require();
        if (db.update("""
                update procurement_lines set rfq_covered=requested_quantity where procurement_id=? and rfq_covered<requested_quantity
                """, id) == 0) {
            return;
        }
        db.update("update procurements set rfq_sent_at=current_timestamp where id=?", id);
        event(id, "MANUAL", actor);
    }

    void cancel(long id) {
        var actor = users.require();
        db.update("update procurement_lines set rfq_covered=0 where procurement_id=? and rfq_covered<>0", id);
        db.update("update procurements set rfq_sent_at=null,rfq_generation=rfq_generation+1 where id=?", id);
        event(id, "CANCEL", actor);
    }

    void clipLine(long lineId, BigDecimal newQuantity) {
        db.update("update procurement_lines set rfq_covered=? where id=? and rfq_covered>?", newQuantity, lineId, newQuantity);
    }

    /**
     * Caller holds the request lock. Acquire the procurement lock before applying
     * or ignoring a confirmed letter.
     */
    void confirmed(long requestId, long letterId, boolean smtp, CurrentUserService.Actor actor) {
        var ids = db.queryForList("select procurement_id from supplier_requests where id=? and procurement_id is not null", Long.class,
                requestId);
        if (ids.isEmpty()) {
            return;
        }
        long purchase = ids.getFirst();
        var versions = db.queryForList("select rfq_generation from procurements where id=? and deleted_at is null for update",
                Long.class, purchase);
        if (versions.isEmpty()) {
            return;
        }
        Long claimed = db.queryForObject("select rfq_claim_generation from supplier_request_letters where id=?", Long.class, letterId);
        if (claimed != null && !versions.getFirst().equals(claimed)) {
            return;
        }
        // Every recipient of a request represents the same snapshot. No replay after a
        // manual reset or line deletion.
        long generation = versions.getFirst();
        if (db.update("update supplier_requests set rfq_applied_generation=? where id=? and rfq_applied_generation is null",
                generation, requestId) == 0) {
            Long applied = db.queryForObject("select rfq_applied_generation from supplier_requests where id=?", Long.class, requestId);
            if (Long.valueOf(generation).equals(applied)) {
                event(purchase, smtp ? "EMAIL" : "MANUAL", actor);
            }
            return;
        }
        var rows = db.query("""
                select s.procurement_line_ref,s.coverage_start,s.quantity from supplier_request_lines s
                join procurement_lines l on l.id=s.procurement_line_ref and l.procurement_id=?
                join project_items i on i.id=l.project_item_id and i.id=s.source_item_id and i.catalog_item_id=s.catalog_id
                join procurements p on p.id=l.procurement_id and coalesce(s.contract_line_id,0)=coalesce(p.contract_line_id,0)
                where s.request_id=?
                """, (rs, n) -> new Portion(rs.getLong(1), rs.getBigDecimal(2), rs.getBigDecimal(3)), purchase, requestId);
        for (var row : rows) {
            db.update("""
                    update procurement_lines set rfq_covered=greatest(rfq_covered,least(requested_quantity,?))
                    where id=? and rfq_covered>=?
                    """, row.start().add(row.qty()), row.id(), row.start());
        }
        event(purchase, smtp ? "EMAIL" : "MANUAL", actor);
    }

    private record Portion(long id, BigDecimal start, BigDecimal qty) {
    }

    private void event(long id, String kind, CurrentUserService.Actor actor) {
        db.update("insert into procurement_rfq_events(procurement_id,kind,actor_id,actor_name) values (?,?,?,?)",
                id, kind, actor.id(), actor.fullName());
    }
}
