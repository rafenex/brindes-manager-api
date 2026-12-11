CREATE TABLE order_item_options (
    id BIGSERIAL PRIMARY KEY,
    order_item_id BIGINT NOT NULL REFERENCES order_items(id) ON DELETE CASCADE,
    quantity INTEGER NOT NULL CHECK (quantity >= 1),
    unit_price NUMERIC(18, 2),
    total_price NUMERIC(28, 2),
    selected BOOLEAN NOT NULL DEFAULT FALSE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT uk_order_item_options_item_quantity UNIQUE (order_item_id, quantity)
);

CREATE INDEX idx_order_item_options_order_item_sort
    ON order_item_options (order_item_id, sort_order, id);
