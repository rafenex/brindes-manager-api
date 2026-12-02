CREATE TABLE suppliers (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL,
    name TEXT NOT NULL CHECK (name ~ '[^[:space:]]'),
    cnpj TEXT,
    phone TEXT,
    email TEXT,
    website TEXT,
    notes TEXT,
    integration_type VARCHAR(6) NOT NULL CHECK (integration_type IN ('MANUAL', 'XBZ')),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP,
    CONSTRAINT fk_suppliers_companies FOREIGN KEY (company_id) REFERENCES companies(id)
);

CREATE INDEX idx_suppliers_company_id ON suppliers(company_id);

CREATE UNIQUE INDEX uk_suppliers_company_active_xbz
    ON suppliers(company_id)
    WHERE active = TRUE AND integration_type = 'XBZ';
