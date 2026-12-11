CREATE TABLE xbz_catalog_product (
    codigo_amigavel text PRIMARY KEY,
    name text
);

CREATE TABLE xbz_catalog_variant (
    codigo_xbz text PRIMARY KEY,
    codigo_amigavel text NOT NULL REFERENCES xbz_catalog_product,
    name text,
    description text,
    primary_color text,
    secondary_color text,
    category text,
    subcategory text,
    image_url text,
    height numeric,
    width numeric,
    depth numeric
);

CREATE INDEX idx_xbz_variant_product ON xbz_catalog_variant (codigo_amigavel);

CREATE TABLE xbz_company_variant (
    company_id bigint NOT NULL REFERENCES companies,
    codigo_xbz text NOT NULL REFERENCES xbz_catalog_variant,
    source_price numeric,
    source_stock bigint,
    stock_reported_in_latest boolean NOT NULL,
    confirmation_status text NOT NULL CHECK (confirmation_status IN ('PRESENT', 'UNCONFIRMED', 'CONFIRMED_ABSENT')),
    PRIMARY KEY (company_id, codigo_xbz)
);

CREATE TABLE xbz_catalog_sync (
    company_id bigint PRIMARY KEY REFERENCES companies,
    last_success_at timestamptz,
    last_product_count integer CHECK (last_product_count >= 0),
    attempt_id uuid,
    attempt_expires_at timestamptz,
    CHECK ((attempt_id IS NULL) = (attempt_expires_at IS NULL))
);
