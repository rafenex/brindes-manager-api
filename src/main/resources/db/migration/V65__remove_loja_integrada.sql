-- Remoção definitiva da integração Loja Integrada (dados legados de DSV, tabelas, colunas, índices e restrições).

-- 1. Limpeza de vínculos e registros legados da Loja Integrada (respeitando FKs)
DELETE FROM order_items
WHERE catalog_variant_id IN (
    SELECT v.id
    FROM catalog_variants v
    JOIN catalog_products p ON p.id = v.product_id
    WHERE p.source = 'LOJA_INTEGRADA'
);

DELETE FROM order_items
WHERE order_id IN (
    SELECT id FROM customer_orders WHERE origin = 'LOJA_INTEGRADA'
);

DELETE FROM customer_orders
WHERE origin = 'LOJA_INTEGRADA';

DELETE FROM product_instagram_posts
WHERE product_id IN (
    SELECT id FROM catalog_products WHERE source = 'LOJA_INTEGRADA'
);

DELETE FROM instagram_post_generation_usage
WHERE product_id IN (
    SELECT id FROM catalog_products WHERE source = 'LOJA_INTEGRADA'
);

DELETE FROM catalog_company_variants
WHERE variant_id IN (
    SELECT v.id
    FROM catalog_variants v
    JOIN catalog_products p ON p.id = v.product_id
    WHERE p.source = 'LOJA_INTEGRADA'
);

DELETE FROM catalog_variants
WHERE product_id IN (
    SELECT id FROM catalog_products WHERE source = 'LOJA_INTEGRADA'
);

DELETE FROM catalog_company_products
WHERE product_id IN (
    SELECT id FROM catalog_products WHERE source = 'LOJA_INTEGRADA'
);

DELETE FROM catalog_products
WHERE source = 'LOJA_INTEGRADA';

UPDATE catalog_products
SET category_id = NULL
WHERE source <> 'MANUAL'
  AND category_id IN (
    SELECT id FROM categories WHERE source = 'LOJA_INTEGRADA'
);

UPDATE catalog_company_products
SET category_id = NULL
WHERE product_id NOT IN (
    SELECT id FROM catalog_products WHERE source = 'MANUAL'
)
  AND category_id IN (
    SELECT id FROM categories WHERE source = 'LOJA_INTEGRADA'
);

UPDATE categories
SET source = 'MANUAL'
WHERE source = 'LOJA_INTEGRADA'
  AND (
      id IN (SELECT category_id FROM catalog_products WHERE category_id IS NOT NULL)
      OR id IN (SELECT category_id FROM catalog_company_products WHERE category_id IS NOT NULL)
  );

DO $$
BEGIN
    IF to_regclass('public.products') IS NOT NULL THEN
        EXECUTE 'UPDATE categories SET source = ''MANUAL'' WHERE source = ''LOJA_INTEGRADA'' AND id IN (SELECT category_id FROM products WHERE category_id IS NOT NULL)';
    END IF;
END $$;

DELETE FROM categories
WHERE source = 'LOJA_INTEGRADA';

DELETE FROM notifications
WHERE metadata ->> 'provider' = 'LOJA_INTEGRADA'
   OR dedup_key LIKE 'integration:LOJA_INTEGRADA:%';

-- 2. Remoção de tabelas exclusivas da Loja Integrada
DROP TABLE IF EXISTS loja_publication_images;
DROP TABLE IF EXISTS loja_publication_variants;
DROP TABLE IF EXISTS loja_publication_categories;
DROP TABLE IF EXISTS loja_publication_locks;
DROP TABLE IF EXISTS loja_publications;
DROP TABLE IF EXISTS loja_batch_items;
DROP TABLE IF EXISTS loja_batch_jobs;
DROP TABLE IF EXISTS loja_request_gate;
DROP TABLE IF EXISTS loja_integrada_settings;

-- 3. Remoção de índices e colunas exclusivos da Loja Integrada
DROP INDEX IF EXISTS uk_catalog_products_loja_integrada_id;
DROP INDEX IF EXISTS uk_catalog_products_loja_integrada_reference;
DROP INDEX IF EXISTS uk_catalog_variants_loja_integrada_id;

ALTER TABLE catalog_products DROP COLUMN IF EXISTS loja_integrada_id;
ALTER TABLE catalog_variants DROP COLUMN IF EXISTS loja_integrada_id;

-- 4. Atualização de restrições (removendo LOJA_INTEGRADA)
ALTER TABLE catalog_products DROP CONSTRAINT IF EXISTS ck_catalog_products_source;
ALTER TABLE catalog_products DROP CONSTRAINT IF EXISTS ck_catalog_products_owner;

ALTER TABLE catalog_products
    ADD CONSTRAINT ck_catalog_products_source
        CHECK (source IN ('MANUAL', 'XBZ')),
    ADD CONSTRAINT ck_catalog_products_owner
        CHECK ((source = 'MANUAL') = (owner_company_id IS NOT NULL));

ALTER TABLE categories DROP CONSTRAINT IF EXISTS ck_categories_source;
ALTER TABLE categories
    ADD CONSTRAINT ck_categories_source
        CHECK (source IN ('MANUAL', 'XBZ'));

ALTER TABLE customer_orders DROP CONSTRAINT IF EXISTS customer_orders_origin_check;
ALTER TABLE customer_orders
    ADD CONSTRAINT customer_orders_origin_check
        CHECK (origin IN ('MANUAL', 'GMAIL', 'SITE_PROPRIO'));
