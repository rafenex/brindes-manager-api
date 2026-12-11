LOCK TABLE categories IN SHARE MODE;

DO $$
DECLARE
    collisions text;
BEGIN
    SELECT string_agg(format('empresa %s, chave %L, nomes %s', company_id, name_key, names), E'\n')
    INTO collisions
    FROM (
        SELECT company_id, LOWER(BTRIM(name)) AS name_key, array_agg(name ORDER BY id) AS names
        FROM categories
        GROUP BY company_id, LOWER(BTRIM(name))
        HAVING count(*) > 1
        ORDER BY company_id, LOWER(BTRIM(name))
        LIMIT 10
    ) conflicts;

    IF collisions IS NOT NULL THEN
        RAISE EXCEPTION 'Categorias com nomes em conflito após normalização'
            USING DETAIL = collisions, HINT = 'Revise os nomes em conflito antes de reaplicar a migração.';
    END IF;
END $$;

CREATE UNIQUE INDEX uk_categories_company_normalized_name
    ON categories (company_id, LOWER(BTRIM(name)));

DROP INDEX uk_categories_company_name;
