-- Apply once to an empty disposable database with Flyway through V18.
INSERT INTO companies (name, active, created_at)
VALUES ('015 Fixture A', true, now()), ('015 Fixture B', true, now());

INSERT INTO app_users (company_id, name, email, password, role, active, created_at)
SELECT id, name, 'fixture-' || id || '@example.test',
       '$2a$12$tdMn2PTOis5tM8bpizq5beFW9KPjpA4T5qN0HHJC2kgit2REXU2KW', 'ADMIN', true, now()
FROM companies WHERE name IN ('015 Fixture A', '015 Fixture B');

INSERT INTO categories (company_id, name, active, created_at)
SELECT id, '015 Category', true, now()
FROM companies WHERE name IN ('015 Fixture A', '015 Fixture B');

INSERT INTO products (company_id, reference, name, base_price, active, category_id, created_at)
SELECT company_id, product.reference, product.name, 25.90, product.active, id, now()
FROM categories
CROSS JOIN (VALUES ('015-ACTIVE', 'Active product', true),
                   ('015-INACTIVE', 'Inactive product', false)) AS product(reference, name, active)
WHERE categories.name = '015 Category';

INSERT INTO customers (company_id, name, company_name, user_id, active, created_at)
SELECT company_id, '015 Contact', '015 Customer', id, true, now()
FROM app_users WHERE email LIKE 'fixture-%@example.test';

INSERT INTO customer_orders (company_id, code, customer_id, user_id, status,
                             total_amount, notes, active, created_at)
SELECT company_id, '015-' || company_id || '-' || status, id, user_id, status,
       CASE status WHEN 'BUDGET' THEN NULL WHEN 'APPROVED' THEN 51.80 ELSE 25.90 END,
       '015 migration fixture', true, now()
FROM customers
CROSS JOIN (VALUES ('BUDGET'), ('APPROVED'), ('IN_PRODUCTION'),
                   ('DELIVERED'), ('CANCELED'), ('PAID')) AS statuses(status)
WHERE company_name = '015 Customer';

INSERT INTO order_items (order_id, product_id, quantity, unit_price, total_price, custom_description)
SELECT o.id, p.id, 1, o.total_amount / repetitions.items, o.total_amount / repetitions.items,
       'Fixture item ' || item
FROM customer_orders o
JOIN products p ON p.company_id = o.company_id
    AND p.reference = CASE o.status WHEN 'DELIVERED' THEN '015-INACTIVE' ELSE '015-ACTIVE' END
CROSS JOIN LATERAL (SELECT CASE o.status WHEN 'APPROVED' THEN 2 ELSE 1 END AS items) repetitions
CROSS JOIN LATERAL generate_series(1, repetitions.items) AS item
WHERE o.notes = '015 migration fixture';

INSERT INTO suppliers (company_id, name, integration_type, created_at)
SELECT id, '015 XBZ', 'XBZ', now() FROM companies WHERE name IN ('015 Fixture A', '015 Fixture B');

INSERT INTO xbz_catalog_product (codigo_amigavel, name) VALUES ('015-XBZ', 'Shared XBZ product');
INSERT INTO xbz_catalog_variant (codigo_xbz, codigo_amigavel, name)
VALUES ('000015', '015-XBZ', 'Shared XBZ variant');

INSERT INTO xbz_company_variant (company_id, codigo_xbz, source_price, source_stock,
                                 stock_reported_in_latest, confirmation_status)
SELECT id, '000015', CASE name WHEN '015 Fixture A' THEN 10 ELSE 15 END,
       CASE name WHEN '015 Fixture A' THEN 20 ELSE 30 END, true, 'PRESENT'
FROM companies WHERE name IN ('015 Fixture A', '015 Fixture B');

INSERT INTO xbz_catalog_sync (company_id, last_success_at, last_product_count)
SELECT id, now(), 1 FROM companies WHERE name IN ('015 Fixture A', '015 Fixture B');
