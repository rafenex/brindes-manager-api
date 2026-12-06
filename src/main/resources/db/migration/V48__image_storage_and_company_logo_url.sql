CREATE TABLE stored_images (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    object_key VARCHAR(255) NOT NULL UNIQUE,
    public_url TEXT NOT NULL UNIQUE,
    content_type VARCHAR(50) NOT NULL,
    original_filename VARCHAR(255),
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    width INTEGER NOT NULL CHECK (width > 0),
    height INTEGER NOT NULL CHECK (height > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted_at TIMESTAMPTZ
);

CREATE INDEX idx_stored_images_company_active
    ON stored_images (company_id, created_at DESC)
    WHERE deleted_at IS NULL;

CREATE INDEX idx_stored_images_active_size
    ON stored_images (deleted_at)
    WHERE deleted_at IS NULL;

ALTER TABLE companies
    ADD COLUMN logo_url TEXT;

-- Descontinua o armazenamento binario de logo da empresa em favor de logo_url (R2 ou URL externa)
UPDATE companies
SET logo = NULL,
    logo_content_type = NULL;
