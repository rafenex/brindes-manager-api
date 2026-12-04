CREATE TABLE loja_integrada_settings (
    company_id BIGINT PRIMARY KEY REFERENCES companies(id),
    encrypted_token TEXT NOT NULL,
    expires_on DATE,
    last_test VARCHAR(20),
    last_test_at TIMESTAMPTZ
);
