ALTER TABLE loja_publication_variants ADD COLUMN completed_fingerprint text;

CREATE TABLE loja_publication_locks (
    company_id bigint PRIMARY KEY REFERENCES companies ON DELETE CASCADE,
    attempt_id uuid NOT NULL,
    expires_at timestamptz NOT NULL
);
