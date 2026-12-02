ALTER TABLE categories
    ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT 'MANUAL' CHECK (source IN ('MANUAL', 'XBZ')),
    ALTER COLUMN name TYPE VARCHAR(150);

ALTER TABLE catalog_company_products
    ADD COLUMN category_id BIGINT REFERENCES categories(id),
    ADD COLUMN category_overridden BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_catalog_company_products_category
    ON catalog_company_products (company_id, category_id);

ALTER TABLE catalog_variants DROP COLUMN source_subcategory;
ALTER TABLE xbz_catalog_variant DROP COLUMN subcategory;
