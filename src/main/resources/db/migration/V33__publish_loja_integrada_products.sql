CREATE TABLE loja_publications (
    company_id bigint NOT NULL,
    product_id bigint NOT NULL,
    external_id bigint CHECK (external_id > 0),
    pending_sku text,
    status text CHECK (status IN ('PUBLISHED', 'WITHDRAWN', 'FAILED')),
    attempted_at timestamptz,
    published_at timestamptz,
    error text,
    PRIMARY KEY (company_id, product_id),
    UNIQUE (company_id, external_id),
    FOREIGN KEY (company_id, product_id) REFERENCES catalog_company_products ON DELETE CASCADE
);

CREATE TABLE loja_publication_variants (
    company_id bigint NOT NULL,
    product_id bigint NOT NULL,
    variant_id bigint NOT NULL,
    external_id bigint CHECK (external_id > 0),
    pending_sku text,
    PRIMARY KEY (company_id, product_id, variant_id),
    UNIQUE (company_id, external_id),
    FOREIGN KEY (company_id, product_id) REFERENCES loja_publications ON DELETE CASCADE,
    FOREIGN KEY (company_id, variant_id) REFERENCES catalog_company_variants ON DELETE CASCADE
);

CREATE TABLE loja_publication_categories (
    company_id bigint NOT NULL REFERENCES companies ON DELETE CASCADE,
    category_id bigint NOT NULL REFERENCES categories ON DELETE CASCADE,
    external_id bigint NOT NULL CHECK (external_id > 0),
    PRIMARY KEY (company_id, category_id)
);

CREATE TABLE loja_publication_images (
    company_id bigint NOT NULL,
    product_id bigint NOT NULL,
    remote_product_id bigint NOT NULL CHECK (remote_product_id > 0),
    url text NOT NULL,
    position integer NOT NULL CHECK (position >= 0),
    external_id bigint CHECK (external_id > 0),
    PRIMARY KEY (company_id, product_id, remote_product_id, url),
    UNIQUE (company_id, product_id, remote_product_id, position),
    FOREIGN KEY (company_id, product_id) REFERENCES loja_publications ON DELETE CASCADE
);
