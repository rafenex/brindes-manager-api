ALTER TABLE order_items
    ADD COLUMN composed_image_url TEXT,
    ADD COLUMN logo_image_url TEXT,
    ADD COLUMN logo_pos_x DOUBLE PRECISION,
    ADD COLUMN logo_pos_y DOUBLE PRECISION,
    ADD COLUMN logo_scale DOUBLE PRECISION,
    ADD COLUMN logo_rotation DOUBLE PRECISION,
    ADD COLUMN logo_remove_white_bg BOOLEAN NOT NULL DEFAULT FALSE;
