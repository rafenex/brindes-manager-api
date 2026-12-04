-- A origem LOJA_INTEGRADA tem 14 caracteres e não cabe em VARCHAR(10).
ALTER TABLE catalog_products ALTER COLUMN source TYPE VARCHAR(20);
ALTER TABLE categories ALTER COLUMN source TYPE VARCHAR(20);
