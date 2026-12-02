CREATE TABLE catalog_products (
    id BIGSERIAL PRIMARY KEY,
    owner_company_id BIGINT REFERENCES companies,
    source VARCHAR(10) NOT NULL CHECK (source IN ('MANUAL', 'XBZ')),
    reference TEXT NOT NULL CHECK (reference ~ '[^[:space:]]'),
    name TEXT,
    description TEXT,
    category_id BIGINT REFERENCES categories,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ,
    CONSTRAINT ck_catalog_products_owner CHECK ((source = 'MANUAL') = (owner_company_id IS NOT NULL)),
    CONSTRAINT ck_catalog_products_manual_category CHECK (source <> 'MANUAL' OR category_id IS NOT NULL)
);

CREATE UNIQUE INDEX uk_catalog_products_manual_reference
    ON catalog_products(owner_company_id, lower(reference))
    WHERE source = 'MANUAL';

CREATE UNIQUE INDEX uk_catalog_products_xbz_reference
    ON catalog_products(lower(reference))
    WHERE source = 'XBZ';

CREATE INDEX idx_catalog_products_listing
    ON catalog_products(lower(coalesce(name, reference)), reference);

CREATE INDEX idx_catalog_products_source ON catalog_products(source);

CREATE TABLE catalog_variants (
    id BIGSERIAL PRIMARY KEY,
    product_id BIGINT NOT NULL REFERENCES catalog_products,
    owner_company_id BIGINT REFERENCES companies,
    reference TEXT,
    external_code TEXT,
    name TEXT,
    description TEXT,
    primary_color TEXT,
    secondary_color TEXT,
    source_category TEXT,
    source_subcategory TEXT,
    image_url TEXT,
    height NUMERIC,
    width NUMERIC,
    depth NUMERIC,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    legacy_product_id BIGINT UNIQUE REFERENCES products,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ,
    CONSTRAINT ck_catalog_variants_identity CHECK (external_code IS NOT NULL OR reference IS NOT NULL)
);

CREATE UNIQUE INDEX uk_catalog_variants_external_code
    ON catalog_variants(external_code)
    WHERE external_code IS NOT NULL;

CREATE UNIQUE INDEX uk_catalog_variants_manual_reference
    ON catalog_variants(owner_company_id, lower(reference))
    WHERE owner_company_id IS NOT NULL;

CREATE INDEX idx_catalog_variants_product ON catalog_variants(product_id);

CREATE TABLE catalog_company_products (
    company_id BIGINT NOT NULL REFERENCES companies,
    product_id BIGINT NOT NULL REFERENCES catalog_products,
    margin_percent NUMERIC(9, 4),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ,
    PRIMARY KEY (company_id, product_id)
);

CREATE INDEX idx_catalog_company_products_product ON catalog_company_products(product_id);

CREATE TABLE catalog_company_variants (
    company_id BIGINT NOT NULL REFERENCES companies,
    variant_id BIGINT NOT NULL REFERENCES catalog_variants,
    supplier_id BIGINT REFERENCES suppliers,
    source_price NUMERIC(12, 2),
    sale_price NUMERIC(12, 2),
    source_stock BIGINT,
    stock_reported_in_latest BOOLEAN NOT NULL DEFAULT FALSE,
    confirmation_status TEXT NOT NULL
        CHECK (confirmation_status IN ('PRESENT', 'UNCONFIRMED', 'CONFIRMED_ABSENT')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ,
    PRIMARY KEY (company_id, variant_id)
);

CREATE INDEX idx_catalog_company_variants_variant ON catalog_company_variants(variant_id);
CREATE INDEX idx_catalog_company_variants_supplier ON catalog_company_variants(supplier_id);

CREATE TABLE catalog_syncs (
    company_id BIGINT PRIMARY KEY REFERENCES companies,
    supplier_id BIGINT REFERENCES suppliers,
    last_success_at TIMESTAMPTZ,
    last_product_count INTEGER CHECK (last_product_count >= 0),
    attempt_id UUID,
    attempt_expires_at TIMESTAMPTZ,
    CHECK ((attempt_id IS NULL) = (attempt_expires_at IS NULL))
);
