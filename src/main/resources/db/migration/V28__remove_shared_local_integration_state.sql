UPDATE catalog_syncs SET last_outcome = NULL, last_operation_at = NULL
WHERE local_credentials_fingerprint IS NOT NULL;

ALTER TABLE catalog_syncs DROP COLUMN local_credentials_fingerprint;
