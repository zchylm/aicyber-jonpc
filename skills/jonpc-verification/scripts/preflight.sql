-- V41 snapshot only. Return aggregate counts, never addresses, IDs or payment references.
-- Run with psql -X -v ON_ERROR_STOP=1 -f preflight.sql on an authorised restored copy.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
DO $check$
DECLARE counts RECORD;
BEGIN
WITH overlap AS (
    SELECT order_id FROM payments
    WHERE provider IN ('STRIPE','BANK_TRANSFER') AND status IN ('CREATED','PROCESSING')
    GROUP BY order_id HAVING count(*) > 1
), processing AS (
    SELECT s.id, s.build_request_id, s.discount_cents,
           (p.amount_cents <> s.amount_cents OR p.currency <> s.currency OR
            s.status <> 'PENDING_PAYMENT') AS mismatch
    FROM payments p JOIN sales_orders s ON s.id = p.order_id
    WHERE p.status = 'PROCESSING'
), invoices AS (
    SELECT i.id FROM sales_invoices i
    LEFT JOIN sales_invoice_lines l ON l.invoice_id = i.id
    GROUP BY i.id
    HAVING count(l.id) = 0 OR sum(l.line_total_cents) <> i.total_cents
        OR sum(l.gst_cents) <> i.gst_cents
        OR sum(l.line_total_cents - l.gst_cents) <> i.subtotal_ex_gst_cents
)
SELECT
    (SELECT count(*) FROM overlap) AS overlapping_orders,
    (SELECT count(*) FROM processing WHERE mismatch) AS payment_mismatches,
    (SELECT count(*) FROM processing p WHERE EXISTS (
        SELECT 1 FROM build_request_system_items i WHERE i.build_request_id = p.build_request_id
        AND NOT EXISTS (
            SELECT 1 FROM system_sale_reservations r
            WHERE r.sales_order_id = p.id AND r.system_build_id = i.system_build_id
              AND r.quantity = i.quantity AND r.expires_at > CURRENT_TIMESTAMP
        )
    )) AS missing_stock_holds,
    (SELECT count(*) FROM processing p WHERE p.discount_cents > 0 AND NOT EXISTS (
        SELECT 1 FROM reward_commitments c WHERE c.order_id = p.id
          AND c.status = 'PROCESSING' AND c.reservation_expires_at > CURRENT_TIMESTAMP
    )) AS missing_discount_holds,
    (SELECT count(*) FROM sales_invoice_lines
     WHERE unit_price_ex_gst_cents <> round((line_total_cents::numeric - gst_cents) / quantity)
    ) AS incompatible_lines,
    (SELECT count(*) FROM invoices) AS inconsistent_invoices
INTO counts;
IF counts.overlapping_orders + counts.payment_mismatches + counts.missing_stock_holds
    + counts.missing_discount_holds + counts.incompatible_lines + counts.inconsistent_invoices <> 0 THEN
    RAISE EXCEPTION 'Reconcile before migration: overlap=% payment=% stock=% discount=% lines=% invoices=%',
        counts.overlapping_orders, counts.payment_mismatches, counts.missing_stock_holds,
        counts.missing_discount_holds, counts.incompatible_lines, counts.inconsistent_invoices;
END IF;
END $check$;
ROLLBACK;
