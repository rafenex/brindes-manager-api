-- Backfill dos produtos manuais existentes.
INSERT INTO catalog_products (owner_company_id, source, reference, name, description, category_id, active,
                              created_at, updated_at)
SELECT p.company_id, 'MANUAL', p.reference, p.name, p.description, p.category_id, p.active,
       p.created_at, p.updated_at
FROM products p
ON CONFLICT (owner_company_id, lower(reference)) WHERE source = 'MANUAL' DO NOTHING;

INSERT INTO catalog_variants (product_id, owner_company_id, reference, external_code, name, description, active,
                              legacy_product_id, created_at, updated_at)
SELECT cp.id, p.company_id, p.reference, NULL, p.name, p.description, p.active,
       p.id, p.created_at, p.updated_at
FROM products p
JOIN catalog_products cp
  ON cp.owner_company_id = p.company_id
 AND cp.source = 'MANUAL'
 AND lower(cp.reference) = lower(p.reference)
ON CONFLICT (legacy_product_id) DO NOTHING;

INSERT INTO catalog_company_products (company_id, product_id)
SELECT DISTINCT p.company_id, cv.product_id
FROM catalog_variants cv
JOIN products p ON p.id = cv.legacy_product_id
ON CONFLICT (company_id, product_id) DO NOTHING;

INSERT INTO catalog_company_variants (company_id, variant_id, supplier_id, source_price, sale_price,
                                      source_stock, stock_reported_in_latest, confirmation_status)
SELECT p.company_id, cv.id, NULL, NULL, p.base_price, NULL, FALSE, 'PRESENT'
FROM catalog_variants cv
JOIN products p ON p.id = cv.legacy_product_id
ON CONFLICT (company_id, variant_id) DO NOTHING;

-- Backfill do catálogo XBZ.
INSERT INTO catalog_products (owner_company_id, source, reference, name, category_id, active)
SELECT NULL, 'XBZ', p.codigo_amigavel, p.name, NULL, TRUE
FROM xbz_catalog_product p
ON CONFLICT (lower(reference)) WHERE source = 'XBZ' DO UPDATE
SET name = excluded.name,
    updated_at = now();

INSERT INTO catalog_variants (product_id, owner_company_id, reference, external_code, name, description,
                              primary_color, secondary_color, source_category, source_subcategory, image_url,
                              height, width, depth, active)
SELECT cp.id, NULL, NULL, v.codigo_xbz, v.name, v.description,
       v.primary_color, v.secondary_color, v.category, v.subcategory, v.image_url,
       v.height, v.width, v.depth, TRUE
FROM xbz_catalog_variant v
JOIN catalog_products cp
  ON cp.source = 'XBZ'
 AND cp.reference = v.codigo_amigavel
ON CONFLICT (external_code) WHERE external_code IS NOT NULL DO UPDATE
SET product_id = excluded.product_id,
    name = excluded.name,
    description = excluded.description,
    primary_color = excluded.primary_color,
    secondary_color = excluded.secondary_color,
    source_category = excluded.source_category,
    source_subcategory = excluded.source_subcategory,
    image_url = excluded.image_url,
    height = excluded.height,
    width = excluded.width,
    depth = excluded.depth,
    updated_at = now();

INSERT INTO catalog_company_products (company_id, product_id)
SELECT DISTINCT c.company_id, v.product_id
FROM xbz_company_variant c
JOIN catalog_variants v ON v.external_code = c.codigo_xbz
ON CONFLICT (company_id, product_id) DO NOTHING;

INSERT INTO catalog_company_variants (company_id, variant_id, supplier_id, source_price, sale_price,
                                      source_stock, stock_reported_in_latest, confirmation_status)
SELECT c.company_id, v.id,
       (SELECT s.id
          FROM suppliers s
         WHERE s.company_id = c.company_id
           AND s.integration_type = 'XBZ'
         ORDER BY s.active DESC, s.id
         LIMIT 1),
       c.source_price, NULL, c.source_stock, c.stock_reported_in_latest, c.confirmation_status
FROM xbz_company_variant c
JOIN catalog_variants v ON v.external_code = c.codigo_xbz
ON CONFLICT (company_id, variant_id) DO UPDATE
SET source_price = COALESCE(excluded.source_price, catalog_company_variants.source_price),
    source_stock = COALESCE(excluded.source_stock, catalog_company_variants.source_stock),
    stock_reported_in_latest = excluded.stock_reported_in_latest,
    confirmation_status = excluded.confirmation_status,
    supplier_id = COALESCE(excluded.supplier_id, catalog_company_variants.supplier_id),
    updated_at = now();

INSERT INTO catalog_syncs (company_id, supplier_id, last_success_at, last_product_count, attempt_id,
                           attempt_expires_at)
SELECT s.company_id,
       (SELECT su.id
          FROM suppliers su
         WHERE su.company_id = s.company_id
           AND su.integration_type = 'XBZ'
         ORDER BY su.active DESC, su.id
         LIMIT 1),
       s.last_success_at, s.last_product_count, s.attempt_id, s.attempt_expires_at
FROM xbz_catalog_sync s
ON CONFLICT (company_id) DO UPDATE
SET supplier_id = COALESCE(excluded.supplier_id, catalog_syncs.supplier_id),
    last_success_at = excluded.last_success_at,
    last_product_count = excluded.last_product_count,
    attempt_id = excluded.attempt_id,
    attempt_expires_at = excluded.attempt_expires_at;
