ALTER TABLE suppliers ADD CONSTRAINT uk_suppliers_id_company UNIQUE (id, company_id);

CREATE TABLE xbz_settings (
    supplier_id BIGINT PRIMARY KEY,
    company_id BIGINT NOT NULL,
    authentication_cnpj TEXT NOT NULL,
    token TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT fk_xbz_settings_supplier_company
        FOREIGN KEY (supplier_id, company_id) REFERENCES suppliers(id, company_id)
);

CREATE TABLE xbz_request_reservations (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    reserved_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_xbz_reservations_company_time
    ON xbz_request_reservations(company_id, reserved_at);
