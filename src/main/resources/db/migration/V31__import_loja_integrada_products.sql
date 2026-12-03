-- Produtos importados da Loja Integrada pertencem à empresa e usam o catálogo unificado.
ALTER TABLE catalog_products DROP CONSTRAINT catalog_products_source_check;
ALTER TABLE catalog_products DROP CONSTRAINT ck_catalog_products_owner;

ALTER TABLE catalog_products
    ADD CONSTRAINT ck_catalog_products_source
        CHECK (source IN ('MANUAL', 'XBZ', 'LOJA_INTEGRADA')),
    ADD CONSTRAINT ck_catalog_products_owner
        CHECK ((source IN ('MANUAL', 'LOJA_INTEGRADA')) = (owner_company_id IS NOT NULL)),
    ADD COLUMN loja_integrada_id BIGINT;

CREATE UNIQUE INDEX uk_catalog_products_loja_integrada_id
    ON catalog_products(owner_company_id, loja_integrada_id)
    WHERE source = 'LOJA_INTEGRADA';

CREATE UNIQUE INDEX uk_catalog_products_loja_integrada_reference
    ON catalog_products(owner_company_id, lower(reference))
    WHERE source = 'LOJA_INTEGRADA';

ALTER TABLE catalog_variants ADD COLUMN loja_integrada_id BIGINT;

CREATE UNIQUE INDEX uk_catalog_variants_loja_integrada_id
    ON catalog_variants(owner_company_id, loja_integrada_id)
    WHERE loja_integrada_id IS NOT NULL;

ALTER TABLE categories DROP CONSTRAINT categories_source_check;
ALTER TABLE categories
    ADD CONSTRAINT ck_categories_source
        CHECK (source IN ('MANUAL', 'XBZ', 'LOJA_INTEGRADA'));

ALTER TABLE loja_integrada_settings
    ADD COLUMN last_import_at TIMESTAMPTZ,
    ADD COLUMN last_import_products INTEGER,
    ADD COLUMN last_import_variants INTEGER,
    ADD COLUMN last_import_skipped INTEGER;
