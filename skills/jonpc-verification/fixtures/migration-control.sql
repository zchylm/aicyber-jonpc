UPDATE payments SET status='CANCELLED' WHERE payment_reference='STRIPE';
UPDATE payments SET amount_cents=190 WHERE payment_reference='BANK_TRANSFER';
UPDATE sales_orders SET discount_cents=0, product_subtotal_cents=190 WHERE order_reference='fixture';
INSERT INTO system_sale_reservations(sales_order_id,system_build_id,quantity,expires_at)
SELECT s.id,i.system_build_id,i.quantity,now()+interval '2 hours' FROM sales_orders s JOIN build_request_system_items i ON s.build_request_id=i.build_request_id WHERE s.order_reference='fixture';
UPDATE sales_invoice_lines SET quantity=1,unit_price_ex_gst_cents=173,line_total_cents=190 WHERE description_snapshot='test';
