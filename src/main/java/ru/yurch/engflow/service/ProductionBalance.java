package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ProductionBalance {

    private final NamedParameterJdbcTemplate jdbc;

    public ProductionBalance(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void check(Long contract, Map<Long, BigDecimal> quantities) {
        if (quantities.isEmpty()) {
            return;
        }
        var params = Map.of("items", quantities.keySet(), "contract", contract);
        // Take locks before reading totals so a waiting transaction sees the preceding
        // commit.
        jdbc.queryForList("select id from project_items where id in (:items) order by id for update", params, Long.class);
        // Parts without procurement retain the existing workshop workflow.
        String sql = """
                select p.project_item_id,
                    coalesce(sum(case when o.contract_line_id=:contract then d.quantity else 0 end),0)-coalesce(t.sent,0) available
                from procurement_lines p join procurements o on p.procurement_id=o.id
                left join supplier_delivery_lines d on d.procurement_line_id=p.id
                left join (
                    select x.project_item_id,sum(i.quantity) sent from transfer_act_items i
                    join transfer_acts a on a.id=i.transfer_act_id
                    join project_item_allocations x on x.id=i.project_item_allocation_id
                    where a.contract_line_id=:contract and a.transferred=true and x.project_item_id in (:items)
                    group by x.project_item_id
                ) t on t.project_item_id=p.project_item_id
                where o.contract_line_id is not null and p.project_item_id in (:items)
                group by p.project_item_id,t.sent
                """;
        jdbc.query(sql, params, row -> {
            if (row.getBigDecimal("available").compareTo(quantities.get(row.getLong("project_item_id"))) < 0) {
                throw new IllegalStateException("Полученного количества недостаточно с учётом подтверждённых передач в цех");
            }
        });
    }
}
