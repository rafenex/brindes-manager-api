ALTER TABLE order_items
    ADD COLUMN IF NOT EXISTS customization_elements TEXT;
