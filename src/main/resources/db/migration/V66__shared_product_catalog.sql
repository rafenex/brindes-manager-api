-- 051: Catalogo de produtos compartilhado entre empresas (evolucao incremental - Alternativa C)
-- Preserva integralmente produtos, variantes, categorias, fornecedores, imagens, pedidos e orcamentos existentes.

ALTER TABLE catalog_products
    ADD COLUMN sharing_scope VARCHAR(16) NOT NULL DEFAULT 'EXCLUSIVE',
    ADD COLUMN shared_name TEXT,
    ADD COLUMN shared_description TEXT,
    ADD COLUMN image_urls JSONB;

ALTER TABLE catalog_products
    ADD CONSTRAINT ck_catalog_products_sharing_scope
        CHECK (sharing_scope IN ('EXCLUSIVE', 'SHARED')),
    ADD CONSTRAINT ck_catalog_products_image_urls_array
        CHECK (image_urls IS NULL OR jsonb_typeof(image_urls) = 'array');

ALTER TABLE catalog_variants
    ADD COLUMN image_urls JSONB;

ALTER TABLE catalog_variants
    ADD CONSTRAINT ck_catalog_variants_image_urls_array
        CHECK (image_urls IS NULL OR jsonb_typeof(image_urls) = 'array');

ALTER TABLE catalog_company_products
    ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN unlinked_at TIMESTAMPTZ;

CREATE INDEX idx_catalog_company_products_company_active
    ON catalog_company_products (company_id, active, product_id);

ALTER TABLE stored_images
    ADD COLUMN shared BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE catalog_product_shares (
    product_id BIGINT NOT NULL REFERENCES catalog_products(id) ON DELETE CASCADE,
    company_id BIGINT NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
    source_company_id BIGINT REFERENCES companies(id) ON DELETE SET NULL,
    granted_by_user_id BIGINT REFERENCES app_users(id) ON DELETE SET NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,
    PRIMARY KEY (product_id, company_id)
);

CREATE INDEX idx_catalog_product_shares_company_active
    ON catalog_product_shares (company_id, active, product_id);

-- Backfill seguro dos dados existentes:
-- 1) Produtos XBZ ja operam com nucleo compartilhado (owner_company_id IS NULL)
UPDATE catalog_products
SET sharing_scope = 'SHARED'
WHERE source = 'XBZ';

-- 2) Garantir category_id preenchida na camada comercial por empresa para manuais existentes
UPDATE catalog_company_products cp
SET category_id = p.category_id
FROM catalog_products p
WHERE cp.product_id = p.id
  AND cp.category_id IS NULL
  AND p.category_id IS NOT NULL;

-- 3) Registrar autorizacao explicita em catalog_product_shares para produtos XBZ ja vinculados
INSERT INTO catalog_product_shares (product_id, company_id, active, granted_at)
SELECT cp.product_id, cp.company_id, TRUE, COALESCE(cp.created_at, now())
FROM catalog_company_products cp
JOIN catalog_products p ON p.id = cp.product_id
WHERE p.source = 'XBZ'
ON CONFLICT (product_id, company_id) DO NOTHING;
