INSERT INTO users(id,email,password_hash,display_name)
VALUES(gen_random_uuid(),'migration@example.invalid','unused','Synthetic');
INSERT INTO build_requests(id,user_id,request_reference,name,email,location,direction,estimated_price,recommended_baseline,configuration_snapshot)
SELECT gen_random_uuid(),id,'fixture','test',email,'test','test',1,1,'{}' FROM users WHERE email='migration@example.invalid';
INSERT INTO build_request_system_items(id,build_request_id,system_build_id,sku_snapshot,name_snapshot,unit_price_cents,quantity,line_total_cents)
SELECT gen_random_uuid(),b.id,s.id,'fixture','fixture',100,2,200 FROM build_requests b CROSS JOIN system_builds s WHERE b.request_reference='fixture' LIMIT 1;
INSERT INTO sales_orders(id,user_id,build_request_id,order_reference,amount_cents,product_subtotal_cents,discount_cents)
SELECT gen_random_uuid(),user_id,id,'fixture',190,200,10 FROM build_requests WHERE request_reference='fixture';
INSERT INTO payments(id,order_id,payment_reference,provider,amount_cents,currency,status,idempotency_key)
SELECT gen_random_uuid(),s.id,v.provider,v.provider,191,'AUD',v.status,v.provider FROM sales_orders s
CROSS JOIN (VALUES ('STRIPE','CREATED'),('BANK_TRANSFER','PROCESSING')) v(provider,status) WHERE s.order_reference='fixture';
INSERT INTO sales_invoices(id,sales_order_id,payment_id,invoice_number,order_reference,
    payment_reference,seller_legal_name,seller_trading_name,seller_abn,seller_address_line,
    seller_email,seller_phone,buyer_name,buyer_email,buyer_customer_reference,subtotal_ex_gst_cents,
    gst_cents,total_cents,amount_paid_cents,issued_at,pdf_content,pdf_sha256)
SELECT gen_random_uuid(),order_id,id,'fixture','fixture','fixture','test','test','test','test',
    'test@example.invalid','test','test','buyer@example.invalid','fixture',173,17,190,190,now(),'x',repeat('0',64)
FROM payments WHERE payment_reference='STRIPE';
-- V41 permits internally balanced rows whose sum disagrees with the invoice.
INSERT INTO sales_invoice_lines(id,invoice_id,line_number,description_snapshot,quantity,
    unit_price_ex_gst_cents,gst_rate_basis_points,gst_cents,line_total_cents,taxable)
SELECT gen_random_uuid(),id,1,'test',2,87,1000,17,191,true FROM sales_invoices WHERE invoice_number='fixture';
