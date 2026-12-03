ALTER TABLE catalog_company_products ADD COLUMN supplier_id bigint NOT NULL;
ALTER TABLE catalog_company_products ADD CONSTRAINT fk_catalog_product_company_supplier
    FOREIGN KEY (supplier_id, company_id) REFERENCES suppliers(id, company_id);
CREATE INDEX idx_catalog_company_products_supplier ON catalog_company_products(company_id, supplier_id);
ALTER TABLE catalog_company_variants DROP COLUMN supplier_id;
ALTER TABLE catalog_syncs ADD COLUMN last_outcome text, ADD COLUMN last_operation_at timestamptz,
    ADD COLUMN local_credentials_fingerprint text;
ALTER TABLE loja_integrada_settings ADD COLUMN last_configured_at timestamptz;
