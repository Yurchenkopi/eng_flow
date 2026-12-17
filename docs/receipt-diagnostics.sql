WITH candidates AS (
    SELECT l.procurement_line_id, count(*) matches_count, min(l.id) candidate_id,
           sum(l.quantity) ordered_qty, min(i.supplier_id) supplier_id, max(i.supplier_id) last_supplier
    FROM supplier_invoice_lines l JOIN supplier_invoices i ON i.id=l.supplier_invoice_id
    WHERE i.payment_submitted_date IS NOT NULL GROUP BY l.procurement_line_id
), receipts AS (
    SELECT l.*, sum(l.quantity) OVER (PARTITION BY l.procurement_line_id) received_qty
    FROM supplier_delivery_lines l
)
SELECT r.id delivery_line, r.supplier_delivery_id, r.procurement_line_id,
       coalesce(c.matches_count,0) candidates_count,
       CASE WHEN c.matches_count=1 THEN c.candidate_id END invoice_line,
       r.received_qty, c.ordered_qty, p.requested_quantity,
       CASE WHEN d.procurement_id<>p.procurement_id OR o.deleted_at IS NOT NULL
                 OR c.supplier_id<>o.supplier_id OR c.last_supplier<>o.supplier_id THEN 'CONTEXT'
            WHEN c.matches_count IS NULL THEN 'MISSING'
            WHEN r.quantity<=0 OR r.received_qty>c.ordered_qty OR c.ordered_qty>p.requested_quantity THEN 'QUANTITY'
            WHEN c.matches_count<>1 THEN 'AMBIGUOUS' ELSE 'OK' END result
FROM receipts r JOIN supplier_deliveries d ON d.id=r.supplier_delivery_id
JOIN procurement_lines p ON p.id=r.procurement_line_id JOIN procurements o ON o.id=p.procurement_id
LEFT JOIN candidates c ON c.procurement_line_id=r.procurement_line_id;
