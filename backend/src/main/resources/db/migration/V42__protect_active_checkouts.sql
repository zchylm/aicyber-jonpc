-- Never choose a winner among existing payment attempts automatically. If the
-- index fails, reconcile the overlapping provider sessions before retrying.
CREATE UNIQUE INDEX payments_one_active_checkout_per_order_idx
    ON payments (order_id)
    WHERE provider IN ('STRIPE', 'BANK_TRANSFER') AND status IN ('CREATED', 'PROCESSING');

-- Protect existing pending reviews as well as new reports. Do not recreate
-- previously released stock or discount positions that may have been sold.
UPDATE system_sale_reservations r SET expires_at = 'infinity'
WHERE r.expires_at > CURRENT_TIMESTAMP AND EXISTS (
    SELECT 1 FROM payments p WHERE p.order_id = r.sales_order_id AND p.status = 'PROCESSING'
);

UPDATE reward_commitments c SET reservation_expires_at = 'infinity'
WHERE c.status = 'PROCESSING' AND c.reservation_expires_at > CURRENT_TIMESTAMP AND EXISTS (
    SELECT 1 FROM payments p WHERE p.order_id = c.order_id AND p.status = 'PROCESSING'
);
