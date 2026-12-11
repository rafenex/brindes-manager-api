CREATE TABLE company_order_sequences (
    company_id BIGINT PRIMARY KEY REFERENCES companies(id) ON DELETE CASCADE,
    last_number BIGINT NOT NULL DEFAULT 0
);

ALTER TABLE customer_orders
    DROP CONSTRAINT IF EXISTS customer_orders_code_key;

CREATE UNIQUE INDEX uk_customer_orders_company_code
    ON customer_orders (company_id, code);
