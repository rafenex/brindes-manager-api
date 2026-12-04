ALTER TABLE order_items
    ALTER COLUMN unit_price TYPE numeric(18,2),
    ALTER COLUMN total_price TYPE numeric(28,2);

ALTER TABLE customer_orders
    ALTER COLUMN total_amount TYPE numeric(38,2);
