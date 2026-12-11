ALTER TABLE customer_orders
    ADD COLUMN sent_at TIMESTAMP,
    ADD COLUMN follow_up_date DATE,
    ADD COLUMN follow_up_completed_at TIMESTAMP;

CREATE INDEX idx_customer_orders_company_followup
    ON customer_orders (company_id, follow_up_date)
    WHERE active = TRUE AND follow_up_date IS NOT NULL AND follow_up_completed_at IS NULL;
