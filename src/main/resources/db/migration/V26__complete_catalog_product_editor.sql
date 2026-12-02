ALTER TABLE catalog_company_products
    ADD COLUMN sale_price NUMERIC(18, 2) CHECK (sale_price >= 0),
    ADD COLUMN display_reference TEXT,
    ADD COLUMN display_name TEXT,
    ADD COLUMN display_description TEXT,
    ADD COLUMN image_urls JSONB;

UPDATE catalog_company_products cp
SET sale_price = prices.sale_price
FROM (
    SELECT cv.company_id, v.product_id, max(cv.sale_price) AS sale_price
    FROM catalog_company_variants cv
    JOIN catalog_variants v ON v.id = cv.variant_id
    GROUP BY cv.company_id, v.product_id
) prices
WHERE prices.company_id = cp.company_id AND prices.product_id = cp.product_id;

ALTER TABLE catalog_company_variants
    DROP COLUMN sale_price,
    ADD COLUMN hidden BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN simple BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN edited BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN display_reference TEXT,
    ADD COLUMN color TEXT,
    ADD COLUMN size TEXT,
    ADD COLUMN image_urls JSONB;

UPDATE catalog_company_variants cv SET simple = TRUE
FROM catalog_variants v JOIN catalog_products p ON p.id = v.product_id
WHERE cv.variant_id = v.id AND p.source = 'MANUAL';
