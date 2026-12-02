ALTER TABLE order_items ADD COLUMN catalog_variant_id BIGINT;
ALTER TABLE order_items ADD COLUMN product_reference TEXT;
ALTER TABLE order_items ADD COLUMN product_name TEXT;

UPDATE order_items oi
SET catalog_variant_id = cv.id,
    product_reference = p.reference,
    product_name = p.name
FROM products p
JOIN catalog_variants cv ON cv.legacy_product_id = p.id
WHERE oi.product_id = p.id;

DO $$
DECLARE
    missing_count bigint;
    sample_ids text;
BEGIN
    SELECT count(*) INTO missing_count FROM order_items WHERE catalog_variant_id IS NULL;
    IF missing_count > 0 THEN
        SELECT string_agg(id::text, ', ' ORDER BY id) INTO sample_ids
        FROM (SELECT id FROM order_items WHERE catalog_variant_id IS NULL ORDER BY id LIMIT 20) missing;
        RAISE EXCEPTION '% order items have no catalog variant', missing_count
            USING DETAIL = 'Sample order_items IDs: ' || sample_ids;
    END IF;
END $$;

ALTER TABLE order_items ALTER COLUMN catalog_variant_id SET NOT NULL;

ALTER TABLE order_items
    ADD CONSTRAINT fk_order_items_catalog_variants
    FOREIGN KEY (catalog_variant_id) REFERENCES catalog_variants(id);

CREATE INDEX idx_order_items_catalog_variant ON order_items(catalog_variant_id);

ALTER TABLE order_items ALTER COLUMN product_id DROP NOT NULL;
