CREATE INDEX idx_catalog_variants_xbz_description
    ON catalog_variants (product_id, external_code, id)
    WHERE active AND external_code IS NOT NULL
      AND nullif(btrim(description), '') IS NOT NULL;
