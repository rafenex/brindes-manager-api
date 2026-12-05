ALTER TABLE catalog_company_products
    ADD COLUMN seo_title VARCHAR(70),
    ADD COLUMN seo_description VARCHAR(320),
    ADD COLUMN seo_slug VARCHAR(200),
    ADD COLUMN seo_title_custom BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN seo_description_custom BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN seo_slug_custom BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE catalog_company_products
    ADD CONSTRAINT chk_ccp_seo_title_len CHECK (seo_title IS NULL OR char_length(seo_title) <= 70),
    ADD CONSTRAINT chk_ccp_seo_description_len CHECK (seo_description IS NULL OR char_length(seo_description) <= 320),
    ADD CONSTRAINT chk_ccp_seo_slug_format CHECK (seo_slug IS NULL OR seo_slug ~ '^[a-z0-9]+(?:-[a-z0-9]+)*$');
