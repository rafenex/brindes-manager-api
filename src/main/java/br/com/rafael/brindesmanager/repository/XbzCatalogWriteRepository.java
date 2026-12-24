package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.XbzCatalogReader.Catalog;
import br.com.rafael.brindesmanager.service.XbzCatalogReader.Variant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.sql.Types;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

@Repository
public class XbzCatalogWriteRepository {
    private static final int BATCH_SIZE = 500;

    private final JdbcTemplate jdbc;
    private final Map<String, String> commercialCategories;
    private final Map<String, String> categoryByGroup;

    private record CategoryMapping(List<String> categories, Map<String, String> groups) {}

    public XbzCatalogWriteRepository(JdbcTemplate jdbc, ObjectMapper mapper) throws IOException {
        this.jdbc = jdbc;
        var categories = new HashMap<String, String>();
        try (var input = new ClassPathResource("xbz-commercial-categories.json").getInputStream()) {
            var mapping = mapper.readerFor(CategoryMapping.class)
                    .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .<CategoryMapping>readValue(input);
            for (String name : mapping.categories()) {
                if (name.isBlank() || name.length() > 150 || name.contains("*")
                        || categories.putIfAbsent(key(name), name) != null) {
                    throw new IllegalStateException("Categoria comercial XBZ inválida: " + name);
                }
            }
            var groups = new HashMap<String, String>();
            mapping.groups().forEach((code, name) -> {
                if (code.isBlank() || !name.equals(categories.get(key(name)))
                        || groups.putIfAbsent(key(code), name) != null) {
                    throw new IllegalStateException("Mapeamento de categoria XBZ inválido: " + code);
                }
            });
            categoryByGroup = Map.copyOf(groups);
        }
        commercialCategories = Map.copyOf(categories);
    }

    public int upsert(long company, Catalog catalog) {
        var products = new TreeMap<String, String>();
        var groupCategories = new LinkedHashMap<String, String>();
        for (var variant : catalog.variants()) {
            products.merge(variant.groupReference(), variant.name() == null ? "" : variant.name(),
                    (prior, current) -> prior.isEmpty() ? current : prior);
            String category = categoryByGroup.get(key(variant.groupReference()));
            if (category == null && variant.category() != null) {
                category = commercialCategories.get(key(variant.category()));
            }
            groupCategories.putIfAbsent(variant.groupReference().toLowerCase(Locale.ROOT), category);
        }
        jdbc.batchUpdate("""
                insert into catalog_products (owner_company_id, source, sharing_scope, reference, name, active)
                values (null, 'XBZ', 'SHARED', ?, nullif(?, ''), true)
                on conflict (lower(reference)) where source = 'XBZ'
                do update set name = excluded.name, sharing_scope = 'SHARED', active = true, updated_at = now()
                """, products.entrySet(), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.getKey());
            statement.setString(2, item.getValue());
        });
        jdbc.batchUpdate("""
                insert into catalog_variants (product_id, owner_company_id, reference, external_code, name,
                    description, primary_color, secondary_color, source_category, image_url,
                    height, width, depth, weight_grams, active)
                values ((select p.id from catalog_products p where p.source = 'XBZ' and lower(p.reference) = lower(?)),
                    null, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)
                on conflict (external_code) where external_code is not null
                do update set product_id = excluded.product_id, name = excluded.name,
                    reference = coalesce(excluded.reference, catalog_variants.reference),
                    description = excluded.description, primary_color = excluded.primary_color,
                    secondary_color = excluded.secondary_color, source_category = excluded.source_category,
                    image_url = excluded.image_url,
                    height = excluded.height, width = excluded.width, depth = excluded.depth,
                    weight_grams = coalesce(excluded.weight_grams, catalog_variants.weight_grams),
                    active = true, updated_at = now()
                """, br.com.rafael.brindesmanager.service.XbzCatalogReader.disambiguateNames(catalog.variants()), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.groupReference());
            statement.setString(2, item.commercialReference());
            statement.setString(3, item.code());
            statement.setString(4, item.name());
            statement.setString(5, item.description());
            statement.setString(6, item.primaryColor());
            statement.setString(7, item.secondaryColor());
            statement.setString(8, item.category());
            statement.setString(9, item.imageUrl());
            statement.setBigDecimal(10, item.height());
            statement.setBigDecimal(11, item.width());
            statement.setBigDecimal(12, item.depth());
            statement.setBigDecimal(13, item.weightGrams());
        });
        String[] codes = catalog.variants().stream().map(Variant::code).toArray(String[]::new);
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    insert into catalog_company_products (company_id, product_id, supplier_id)
                    select distinct companies.company_id, v.product_id, s.id from catalog_variants v
                    cross join lateral (
                        select cast(? as bigint) as company_id
                        union
                        select cv.company_id from catalog_company_variants cv where cv.variant_id = v.id
                    ) companies
                    join suppliers s on s.company_id = companies.company_id and s.integration_type = 'XBZ' and s.active
                    where v.external_code = any (?)
                    on conflict (company_id, product_id) do nothing
                    """);
            statement.setLong(1, company);
            statement.setArray(2, connection.createArrayOf("text", codes));
            return statement;
        });
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    insert into catalog_product_shares (product_id, company_id, active, granted_at)
                    select distinct v.product_id, ?, true, now()
                    from catalog_variants v
                    join catalog_company_products cp on cp.product_id = v.product_id and cp.company_id = ? and cp.active = true
                    where v.external_code = any (?)
                    on conflict (product_id, company_id) do nothing
                    """);
            statement.setLong(1, company);
            statement.setLong(2, company);
            statement.setArray(3, connection.createArrayOf("text", codes));
            return statement;
        });
        syncCategories(company, groupCategories);
        jdbc.batchUpdate("""
                insert into catalog_company_variants (company_id, variant_id, source_price,
                    source_stock, stock_reported_in_latest, confirmation_status)
                select ?, v.id, ?, ?, ?, 'PRESENT'
                from catalog_variants v
                join catalog_company_products cp on cp.product_id = v.product_id and cp.company_id = ?
                where v.external_code = ?
                on conflict (company_id, variant_id) do update set
                    source_price = coalesce(excluded.source_price, catalog_company_variants.source_price),
                    source_stock = coalesce(excluded.source_stock, catalog_company_variants.source_stock),
                    stock_reported_in_latest = excluded.stock_reported_in_latest,
                    confirmation_status = excluded.confirmation_status,
                    updated_at = now()
                """, catalog.variants(), BATCH_SIZE, (statement, item) -> {
            statement.setLong(1, company);
            statement.setBigDecimal(2, item.price());
            statement.setObject(3, item.stock(), Types.BIGINT);
            statement.setBoolean(4, item.stock() != null);
            statement.setLong(5, company);
            statement.setString(6, item.code());
        });
        jdbc.update("""
                update catalog_company_products cp
                set sale_price = round(costs.origin * (1 + cp.markup_percent * 0.01), 2)
                from (
                    select v.product_id, max(cv.source_price)::numeric(32, 12) as origin
                    from catalog_company_variants cv join catalog_variants v on v.id = cv.variant_id
                    where cv.company_id = ? and not cv.hidden and cv.source_price > 0 and v.external_code is not null
                    group by v.product_id
                ) costs
                where cp.company_id = ? and cp.product_id = costs.product_id
                  and cp.markup_percent >= 0
                  and round(costs.origin * (1 + cp.markup_percent * 0.01), 2) < 10000000000000000
                """, company, company);
        return products.size();
    }

    private void syncCategories(long company, Map<String, String> groupCategories) {
        if (groupCategories.isEmpty()) {
            return;
        }
        var names = new TreeMap<String, String>();
        groupCategories.values().stream().filter(java.util.Objects::nonNull)
                .forEach(name -> names.putIfAbsent(key(name), name));
        jdbc.batchUpdate("""
                insert into categories (company_id, name, source, active, created_at)
                values (?, ?, 'XBZ', true, now())
                on conflict (company_id, lower(btrim(name))) do update
                set active = true, updated_at = now()
                where not categories.active
                """, names.values(), BATCH_SIZE, (statement, name) -> {
            statement.setLong(1, company);
            statement.setString(2, name);
        });
        String[] references = groupCategories.keySet().toArray(String[]::new);
        String[] categoryNames = groupCategories.values().toArray(String[]::new);
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    update catalog_company_products cp
                    set category_id = c.id, updated_at = now()
                    from catalog_products p
                    join unnest(?::text[], ?::text[]) as mapping(group_reference, category_name)
                      on lower(p.reference) = lower(mapping.group_reference)
                    left join categories c on c.company_id = ?
                      and lower(btrim(c.name)) = lower(btrim(mapping.category_name))
                    where p.id = cp.product_id and p.source = 'XBZ'
                      and cp.company_id = ? and not cp.category_overridden
                      and cp.category_id is distinct from c.id
                    """);
            statement.setArray(1, connection.createArrayOf("text", references));
            statement.setArray(2, connection.createArrayOf("text", categoryNames));
            statement.setLong(3, company);
            statement.setLong(4, company);
            return statement;
        });
    }

    private static String key(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    public void reconcile(long company, Catalog catalog) {
        var codes = catalog.variants().stream().map(Variant::code).toArray(String[]::new);
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    update catalog_company_variants cv
                    set confirmation_status = ?, stock_reported_in_latest = false, updated_at = now()
                    from catalog_variants v
                    join catalog_products p on p.id = v.product_id
                    where cv.variant_id = v.id and cv.company_id = ? and p.source = 'XBZ'
                      and v.external_code <> all (?)
                    """);
            statement.setString(1, catalog.completenessConfirmed() ? "CONFIRMED_ABSENT" : "UNCONFIRMED");
            statement.setLong(2, company);
            statement.setArray(3, connection.createArrayOf("text", codes));
            return statement;
        });
    }
}
