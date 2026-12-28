-- A rounded unit is informational. The invoice records exact line GST and gross cents.
-- Preserve the exact equality for single units and allow only the nearest cent for multi-unit lines.
ALTER TABLE sales_invoice_lines
    DROP CONSTRAINT sales_invoice_lines_amounts_check,
    ADD CONSTRAINT sales_invoice_lines_amounts_check CHECK (
        unit_price_ex_gst_cents = round((line_total_cents::numeric - gst_cents) / quantity)
    );
