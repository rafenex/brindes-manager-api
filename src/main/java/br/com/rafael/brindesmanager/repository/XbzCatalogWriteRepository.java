package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.XbzCatalogReader.Catalog;
import br.com.rafael.brindesmanager.service.XbzCatalogReader.Variant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.TreeMap;

@Repository
@RequiredArgsConstructor
public class XbzCatalogWriteRepository {
    private static final int BATCH_SIZE = 500;
    private final JdbcTemplate jdbc;

    public int upsert(long company, long supplier, Catalog catalog) {
        var products = new TreeMap<String, String>();
        for (var variant : catalog.variants()) {
            products.merge(variant.groupReference(), variant.name() == null ? "" : variant.name(),
                    (prior, current) -> prior.isEmpty() ? current : prior);
        }
        jdbc.batchUpdate("""
                insert into catalog_products (owner_company_id, source, reference, name, active)
                values (null, 'XBZ', ?, nullif(?, ''), true)
                on conflict (lower(reference)) where source = 'XBZ'
                do update set name = excluded.name, active = true, updated_at = now()
                """, products.entrySet(), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.getKey());
            statement.setString(2, item.getValue());
        });
        jdbc.batchUpdate("""
                insert into catalog_variants (product_id, owner_company_id, reference, external_code, name,
                    description, primary_color, secondary_color, source_category, source_subcategory, image_url,
                    height, width, depth, active)
                values ((select p.id from catalog_products p where p.source = 'XBZ' and lower(p.reference) = lower(?)),
                    null, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)
                on conflict (external_code) where external_code is not null
                do update set product_id = excluded.product_id, name = excluded.name,
                    reference = coalesce(excluded.reference, catalog_variants.reference),
                    description = excluded.description, primary_color = excluded.primary_color,
                    secondary_color = excluded.secondary_color, source_category = excluded.source_category,
                    source_subcategory = excluded.source_subcategory, image_url = excluded.image_url,
                    height = excluded.height, width = excluded.width, depth = excluded.depth,
                    active = true, updated_at = now()
                """, catalog.variants(), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.groupReference());
            statement.setString(2, item.commercialReference());
            statement.setString(3, item.code());
            statement.setString(4, item.name());
            statement.setString(5, item.description());
            statement.setString(6, item.primaryColor());
            statement.setString(7, item.secondaryColor());
            statement.setString(8, item.category());
            statement.setString(9, item.subcategory());
            statement.setString(10, item.imageUrl());
            statement.setBigDecimal(11, item.height());
            statement.setBigDecimal(12, item.width());
            statement.setBigDecimal(13, item.depth());
        });
        String[] codes = catalog.variants().stream().map(Variant::code).toArray(String[]::new);
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    insert into catalog_company_products (company_id, product_id)
                    select distinct companies.company_id, v.product_id from catalog_variants v
                    cross join lateral (
                        select cast(? as bigint) as company_id
                        union
                        select cv.company_id from catalog_company_variants cv where cv.variant_id = v.id
                    ) companies
                    where v.external_code = any (?)
                    on conflict (company_id, product_id) do nothing
                    """);
            statement.setLong(1, company);
            statement.setArray(2, connection.createArrayOf("text", codes));
            return statement;
        });
        jdbc.batchUpdate("""
                insert into catalog_company_variants (company_id, variant_id, supplier_id, source_price,
                    sale_price, source_stock, stock_reported_in_latest, confirmation_status)
                select ?, v.id, ?, incoming.price,
                    case when incoming.price > 0 and cp.margin_percent >= 0 and cp.margin_percent < 100
                         then round(incoming.price::numeric(32,12) * 100 / (100 - cp.margin_percent), 2) end,
                    ?, ?, 'PRESENT'
                from catalog_variants v
                cross join (select cast(? as numeric(12,2)) as price) incoming
                join catalog_company_products cp on cp.product_id = v.product_id and cp.company_id = ?
                where v.external_code = ?
                on conflict (company_id, variant_id) do update set
                    supplier_id = excluded.supplier_id,
                    source_price = coalesce(excluded.source_price, catalog_company_variants.source_price),
                    sale_price = case when excluded.source_price is not null
                                      and excluded.source_price is distinct from catalog_company_variants.source_price
                                      then excluded.sale_price else catalog_company_variants.sale_price end,
                    source_stock = coalesce(excluded.source_stock, catalog_company_variants.source_stock),
                    stock_reported_in_latest = excluded.stock_reported_in_latest,
                    confirmation_status = excluded.confirmation_status,
                    updated_at = now()
                """, catalog.variants(), BATCH_SIZE, (statement, item) -> {
            statement.setLong(1, company);
            statement.setLong(2, supplier);
            statement.setObject(3, item.stock(), java.sql.Types.BIGINT);
            statement.setBoolean(4, item.stock() != null);
            statement.setBigDecimal(5, item.price());
            statement.setLong(6, company);
            statement.setString(7, item.code());
        });
        return products.size();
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
