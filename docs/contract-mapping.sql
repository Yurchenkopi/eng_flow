-- PostgreSQL, schema 032. Read-only. Work on a private copy.
-- Add one VALUES tuple per document after the placeholder:
-- , ('purchase', document_id, contract_line_id, false)
-- , ('purchase', document_id, NULL, true)  -- explicitly preliminary
-- , ('act' | 'laser' | 'material', document_id, contract_line_id, false)
-- A draft candidate needs explicit approval and activation before cutover.
WITH input(kind, doc, line, preliminary) AS (
    VALUES (NULL::text, NULL::bigint, NULL::bigint, NULL::boolean)
), choices AS (
    SELECT kind, doc, count(*) copies, min(line) line, bool_or(preliminary) preliminary
    FROM input WHERE kind IS NOT NULL OR doc IS NOT NULL GROUP BY kind, doc
), obligations AS (
    SELECT pl.procurement_id, array_agg(DISTINCT b.id ORDER BY b.id) invoices,
           bool_or(b.payment_submitted_date IS NOT NULL OR b.paid_date IS NOT NULL
                   OR EXISTS (SELECT 1 FROM supplier_delivery_lines r WHERE r.supplier_invoice_line_id=i.id)
                   OR EXISTS (SELECT 1 FROM material_transfer_invoice_allocations m WHERE m.supplier_invoice_line_id=i.id)) committed
    FROM procurement_lines pl JOIN supplier_invoice_lines i ON i.procurement_line_id=pl.id
    JOIN supplier_invoices b ON b.id=i.supplier_invoice_id GROUP BY pl.procurement_id
), documents AS (
    SELECT 'purchase' kind, id doc, project_id FROM procurements WHERE deleted_at IS NULL
    UNION ALL SELECT 'act', id, project_id FROM transfer_acts
    UNION ALL SELECT 'laser', id, project_id FROM laser_cutting_orders
    UNION ALL SELECT 'material', id, project_id FROM material_transfers
), dependencies AS (
    SELECT 'act' kind, t.transfer_act_id doc, 'laser' source, l.laser_cutting_order_id source_id
    FROM transfer_act_items t JOIN laser_cutting_items l ON l.id=t.laser_cutting_item_id
    UNION ALL
    SELECT 'material', m.material_transfer_id, 'purchase', p.procurement_id
    FROM material_transfer_items m JOIN material_transfer_invoice_allocations a ON a.material_transfer_item_id=m.id
    JOIN supplier_invoice_lines i ON i.id=a.supplier_invoice_line_id JOIN procurement_lines p ON p.id=i.procurement_line_id
)
SELECT kind, doc, d.project_id, o.invoices, c.line, l.status,
       CASE WHEN d.doc IS NULL THEN 'UNKNOWN_DOCUMENT'
            WHEN c.copies IS NULL THEN 'UNMAPPED'
            WHEN c.copies<>1 THEN 'DUPLICATE'
            WHEN c.preliminary AND (kind<>'purchase' OR c.line IS NOT NULL OR o.committed) THEN 'INVALID_PRELIMINARY'
            WHEN c.preliminary THEN 'PRELIMINARY'
            WHEN l.id IS NULL THEN 'UNKNOWN_LINE'
            WHEN l.project_id<>d.project_id THEN 'WRONG_PROJECT'
            WHEN EXISTS (SELECT 1 FROM dependencies x LEFT JOIN choices s ON s.kind=x.source AND s.doc=x.source_id
                         WHERE x.kind=d.kind AND x.doc=d.doc AND s.line IS DISTINCT FROM c.line) THEN 'CHECK_SOURCE'
            WHEN l.status<>'ACTIVE' THEN 'NOT_ACTIVE'
            ELSE 'MATCH' END result
FROM documents d FULL JOIN choices c USING(kind,doc)
LEFT JOIN contract_lines l ON l.id=c.line
LEFT JOIN obligations o ON d.kind='purchase' AND o.procurement_id=d.doc
ORDER BY 1,2;

-- Submitted headers without lines cannot inherit a project. Receipts pre-dating
-- payment enforcement are historical evidence, never automatic proof of payment.
SELECT i.id invoice_id, i.invoice_number, i.payment_submitted_date, i.paid_date,
       count(DISTINCT b.id) invoice_lines, array_agg(DISTINCT d.supplier_delivery_id)
           FILTER (WHERE d.id IS NOT NULL) receipts
FROM supplier_invoices i LEFT JOIN supplier_invoice_lines b ON b.supplier_invoice_id=i.id
LEFT JOIN supplier_delivery_lines d ON d.supplier_invoice_line_id=b.id
GROUP BY i.id
HAVING (count(b.id)=0 AND (i.payment_submitted_date IS NOT NULL OR i.paid_date IS NOT NULL))
    OR (count(d.id)>0 AND i.paid_date IS NULL)
ORDER BY i.id;

-- Lower bound on shortages even before separating contracts. Aggregate both sides independently.
WITH receipts AS (
    SELECT p.project_item_id, sum(d.quantity) qty FROM procurement_lines p
    JOIN supplier_delivery_lines d ON d.procurement_line_id=p.id GROUP BY p.project_item_id
), sent AS (
    SELECT a.project_item_id, sum(t.quantity) qty, array_agg(DISTINCT h.id) acts
    FROM transfer_act_items t JOIN transfer_acts h ON h.id=t.transfer_act_id
    JOIN project_item_allocations a ON a.id=t.project_item_allocation_id
    WHERE h.transferred GROUP BY a.project_item_id
)
SELECT i.project_id, i.id item_id, c.designation, s.acts, s.qty sent, coalesce(r.qty,0) received
FROM sent s JOIN project_items i ON i.id=s.project_item_id JOIN catalog_items c ON c.id=i.catalog_item_id
LEFT JOIN receipts r ON r.project_item_id=i.id
WHERE s.qty>coalesce(r.qty,0) AND EXISTS (SELECT 1 FROM procurement_lines p WHERE p.project_item_id=i.id);
