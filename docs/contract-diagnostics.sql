-- Read-only diagnostics after cutover, with quantities checked within each ContractLine.
WITH required AS (
    SELECT i.project_id, i.id item_id, coalesce(sum(a.quantity),0) needed
    FROM project_items i LEFT JOIN project_item_allocations a ON a.project_item_id=i.id
    GROUP BY i.project_id,i.id
), received AS (
    SELECT supplier_invoice_line_id, sum(quantity) qty
    FROM supplier_delivery_lines GROUP BY supplier_invoice_line_id
), billed AS (
    SELECT l.procurement_line_id, sum(l.quantity) qty,
           sum(CASE WHEN i.payment_submitted_date IS NOT NULL THEN l.quantity ELSE 0 END) submitted,
           sum(CASE WHEN i.paid_date IS NOT NULL THEN l.quantity ELSE 0 END) paid,
           sum(coalesce(r.qty,0)) delivered,
           max(CASE WHEN r.qty>l.quantity THEN 1 ELSE 0 END) excess
    FROM supplier_invoice_lines l JOIN supplier_invoices i ON i.id=l.supplier_invoice_id
    LEFT JOIN received r ON r.supplier_invoice_line_id=l.id
    GROUP BY l.procurement_line_id
), planned AS (
    SELECT l.project_item_id, coalesce(p.contract_line_id,0) context_id, sum(l.requested_quantity) requested,
           sum(b.submitted) submitted, sum(b.paid) paid, sum(b.delivered) delivered,
           max(CASE WHEN b.qty>l.requested_quantity OR b.excess=1 OR b.delivered>b.submitted
                     OR l.requested_quantity<=0 OR i.project_id<>p.project_id THEN 1 ELSE 0 END) mismatch
    FROM procurement_lines l JOIN procurements p ON p.id=l.procurement_id
    JOIN project_items i ON i.id=l.project_item_id
    LEFT JOIN billed b ON b.procurement_line_id=l.id WHERE p.deleted_at IS NULL
    GROUP BY l.project_item_id,coalesce(p.contract_line_id,0)
), sent AS (
    SELECT a.project_item_id, h.contract_line_id context_id, sum(t.quantity) qty
    FROM transfer_act_items t JOIN transfer_acts h ON h.id=t.transfer_act_id
    JOIN project_item_allocations a ON a.id=t.project_item_allocation_id
    WHERE h.transferred=true GROUP BY a.project_item_id,h.contract_line_id
), contexts AS (
    SELECT r.item_id,r.project_id,coalesce(c.id,0) context_id,r.needed*coalesce(c.quantity,1) needed
    FROM required r LEFT JOIN contract_lines c ON c.project_id=r.project_id
    UNION
    SELECT r.item_id,r.project_id,0 context_id,r.needed FROM required r
    WHERE EXISTS(SELECT 1 FROM planned p WHERE p.project_item_id=r.item_id AND p.context_id=0)
), summary AS (
    SELECT r.project_id, count(DISTINCT r.item_id) item_count,
           max(CASE WHEN p.submitted>0 THEN 1 ELSE 0 END) submitted,
           max(CASE WHEN p.paid>0 THEN 1 ELSE 0 END) paid,
           max(CASE WHEN p.delivered>0 THEN 1 ELSE 0 END) delivered,
           count(DISTINCT CASE WHEN r.needed<=0 OR p.requested>r.needed OR p.mismatch=1 OR s.qty>r.needed
                     OR (p.requested IS NOT NULL AND s.qty>coalesce(p.delivered,0)) THEN r.item_id END) review_items
    FROM contexts r LEFT JOIN planned p ON p.project_item_id=r.item_id AND p.context_id=r.context_id
    LEFT JOIN sent s ON s.project_item_id=r.item_id AND s.context_id=r.context_id GROUP BY r.project_id
)
SELECT p.id,p.designation,p.name,(select sum(quantity) from contract_lines where project_id=p.id and status in ('ACTIVE','COMPLETED')) contracted_units,p.customer_id,o.name customer,
       p.completion_date actual_completion,p.status,coalesce(s.item_count,0) items,
       EXISTS(SELECT 1 FROM procurements q WHERE q.project_id=p.id AND q.deleted_at IS NULL) has_procurements,
       coalesce(s.submitted,0)=1 has_submitted,coalesce(s.paid,0)=1 has_paid,coalesce(s.delivered,0)=1 has_receipts,
       EXISTS(SELECT 1 FROM transfer_acts a WHERE a.project_id=p.id) has_acts,
       EXISTS(SELECT 1 FROM material_transfers m WHERE m.project_id=p.id) has_transfers,
       EXISTS(SELECT 1 FROM laser_cutting_orders c WHERE c.project_id=p.id) has_laser_orders,
       coalesce(s.review_items,0) review_items
FROM projects p LEFT JOIN organizations o ON o.id=p.customer_id
LEFT JOIN summary s ON s.project_id=p.id ORDER BY p.designation;
