ALTER TABLE order_items
    ALTER COLUMN unit_price DROP NOT NULL,
    ALTER COLUMN total_price DROP NOT NULL;

ALTER TABLE customer_orders
    ALTER COLUMN total_amount DROP NOT NULL;
