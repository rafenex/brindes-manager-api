ALTER TABLE companies
    ADD COLUMN code VARCHAR(32);

CREATE UNIQUE INDEX uk_companies_code_upper
    ON companies (UPPER(code))
    WHERE code IS NOT NULL;

ALTER TABLE catalog_company_products
    ADD COLUMN own_site_published BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN own_site_published_at TIMESTAMPTZ;

CREATE INDEX idx_catalog_company_products_own_site
    ON catalog_company_products (company_id, own_site_published)
    WHERE own_site_published = TRUE;
