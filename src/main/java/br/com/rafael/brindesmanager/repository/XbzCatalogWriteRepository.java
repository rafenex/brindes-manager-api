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

    public int upsert(long company, Catalog catalog) {
        var products = new TreeMap<String, String>();
        for (var variant : catalog.variants()) {
            products.merge(variant.reference(), variant.name() == null ? "" : variant.name(),
                    (prior, current) -> prior.isEmpty() ? current : prior);
        }
        jdbc.batchUpdate("""
                insert into xbz_catalog_product (codigo_amigavel, name) values (?, nullif(?, ''))
                on conflict (codigo_amigavel) do update set name = excluded.name
                """, products.entrySet(), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.getKey());
            statement.setString(2, item.getValue());
        });
        jdbc.batchUpdate("""
                insert into xbz_catalog_variant (codigo_xbz, codigo_amigavel, name, description, primary_color,
                    secondary_color, category, subcategory, image_url, height, width, depth)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (codigo_xbz) do update set codigo_amigavel = excluded.codigo_amigavel, name = excluded.name,
                    description = excluded.description, primary_color = excluded.primary_color,
                    secondary_color = excluded.secondary_color, category = excluded.category,
                    subcategory = excluded.subcategory, image_url = excluded.image_url, height = excluded.height,
                    width = excluded.width, depth = excluded.depth
                """, catalog.variants(), BATCH_SIZE, (statement, item) -> {
            statement.setString(1, item.code());
            statement.setString(2, item.reference());
            statement.setString(3, item.name());
            statement.setString(4, item.description());
            statement.setString(5, item.primaryColor());
            statement.setString(6, item.secondaryColor());
            statement.setString(7, item.category());
            statement.setString(8, item.subcategory());
            statement.setString(9, item.imageUrl());
            statement.setBigDecimal(10, item.height());
            statement.setBigDecimal(11, item.width());
            statement.setBigDecimal(12, item.depth());
        });
        jdbc.batchUpdate("""
                insert into xbz_company_variant (company_id, codigo_xbz, source_price, source_stock,
                    stock_reported_in_latest, confirmation_status)
                values (?, ?, ?, ?, ?, 'PRESENT')
                on conflict (company_id, codigo_xbz) do update set
                    source_price = coalesce(excluded.source_price, xbz_company_variant.source_price),
                    source_stock = coalesce(excluded.source_stock, xbz_company_variant.source_stock),
                    stock_reported_in_latest = excluded.stock_reported_in_latest,
                    confirmation_status = excluded.confirmation_status
                """, catalog.variants(), BATCH_SIZE, (statement, item) -> {
            statement.setLong(1, company);
            statement.setString(2, item.code());
            statement.setBigDecimal(3, item.price());
            statement.setObject(4, item.stock(), java.sql.Types.BIGINT);
            statement.setBoolean(5, item.stock() != null);
        });
        return products.size();
    }

    public void reconcile(long company, Catalog catalog) {
        var codes = catalog.variants().stream().map(Variant::code).toArray(String[]::new);
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    update xbz_company_variant set confirmation_status = ?, stock_reported_in_latest = false
                    where company_id = ? and codigo_xbz <> all (?)
                    """);
            statement.setString(1, catalog.completenessConfirmed() ? "CONFIRMED_ABSENT" : "UNCONFIRMED");
            statement.setLong(2, company);
            statement.setArray(3, connection.createArrayOf("text", codes));
            return statement;
        });
    }
}
