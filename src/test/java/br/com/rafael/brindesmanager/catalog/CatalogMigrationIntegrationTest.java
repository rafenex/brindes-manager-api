package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogMigrationIntegrationTest extends CatalogIntegrationSupport {

    private static final String LEGACY_REFERENCE = "MIG-LEGACY-1";
    private static final String XBZ_GROUP = "MIG-GRP-1";
    private static final String XBZ_CODE = "MIG-VAR-1";

    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void backfillsLegacyDataAndCanBeReappliedWithoutDuplicates() {
        var fixture = fixture();
        long category = createProduct(fixture, "MIG-ANCHOR", "Âncora", new BigDecimal("1.00"), "Migração")
                .path("categoryId").asLong();

        try {
            long legacyId = jdbc.queryForObject("""
                    insert into products (reference, name, description, base_price, active, category_id,
                                          created_at, company_id)
                    values (?, 'Produto legado', 'Descrição legada', 9.90, true, ?, ?, ?) returning id
                    """, Long.class, LEGACY_REFERENCE, category, LocalDateTime.now(), fixture.company());

            jdbc.update("insert into xbz_catalog_product (codigo_amigavel, name) values (?, 'Grupo legado')",
                    XBZ_GROUP);
            jdbc.update("""
                    insert into xbz_catalog_variant (codigo_xbz, codigo_amigavel, name, description, height, width,
                                                     depth, image_url)
                    values (?, ?, 'Variação legada', 'Descrição XBZ', 3.5, 2.5, 1.5, 'https://example.test/x.png')
                    """, XBZ_CODE, XBZ_GROUP);
            jdbc.update("""
                    insert into xbz_company_variant (company_id, codigo_xbz, source_price, source_stock,
                                                     stock_reported_in_latest, confirmation_status)
                    values (?, ?, 4.25, 11, true, 'PRESENT')
                    """, fixture.company(), XBZ_CODE);

            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                // Replay V20 with the columns that existed before V25.
                jdbc.execute("alter table xbz_catalog_variant add column subcategory text");
                jdbc.execute("alter table catalog_variants add column source_subcategory text");
                jdbc.execute("alter table catalog_company_variants add column sale_price numeric(18, 2)");
                jdbc.execute("alter table catalog_company_variants add column supplier_id bigint");
                jdbc.execute("alter table catalog_company_products alter column supplier_id set default "
                        + manualSupplier(fixture.token()));
                backfill();
                backfill();
                jdbc.update("""
                        update catalog_company_products cp set sale_price = cv.sale_price
                        from catalog_company_variants cv join catalog_variants v on v.id = cv.variant_id
                        where v.product_id = cp.product_id and cv.company_id = cp.company_id and cp.company_id = ?
                        """, fixture.company());
                jdbc.execute("alter table catalog_company_products alter column supplier_id drop default");
                jdbc.execute("alter table catalog_company_variants drop column supplier_id");
                jdbc.execute("alter table catalog_company_variants drop column sale_price");
                jdbc.execute("alter table catalog_variants drop column source_subcategory");
                jdbc.execute("alter table xbz_catalog_variant drop column subcategory");
            });

            var manual = jdbc.queryForMap("""
                    select p.id, p.source, v.id as variant_id, v.legacy_product_id,
                           cp.sale_price, cp.company_id
                    from catalog_products p
                    join catalog_variants v on v.product_id = p.id
                    join catalog_company_variants cv on cv.variant_id = v.id
                    join catalog_company_products cp on cp.product_id = p.id and cp.company_id = cv.company_id
                    where p.source = 'MANUAL' and p.reference = ? and p.owner_company_id = ?
                    """, LEGACY_REFERENCE, fixture.company());
            assertThat(manual.get("legacy_product_id")).isEqualTo(legacyId);
            assertThat(manual.get("company_id")).isEqualTo(fixture.company());
            assertThat((BigDecimal) manual.get("sale_price")).isEqualByComparingTo("9.90");

            var xbz = jdbc.queryForMap("""
                    select v.id as variant_id, p.reference, cv.source_price, cv.source_stock,
                           cv.stock_reported_in_latest, cv.confirmation_status
                    from catalog_variants v
                    join catalog_products p on p.id = v.product_id
                    join catalog_company_variants cv on cv.variant_id = v.id
                    where v.external_code = ? and cv.company_id = ?
                    """, XBZ_CODE, fixture.company());
            assertThat(xbz.get("reference")).isEqualTo(XBZ_GROUP);
            assertThat((BigDecimal) xbz.get("source_price")).isEqualByComparingTo("4.25");
            assertThat(xbz.get("source_stock")).isEqualTo(11L);
            assertThat(xbz.get("confirmation_status")).isEqualTo("PRESENT");
            assertThat(xbz.get("variant_id")).isEqualTo(manualVariant(XBZ_CODE));

            assertThat(count("""
                    select count(*) from catalog_products where source = 'MANUAL' and lower(reference) = lower(?)
                    """, LEGACY_REFERENCE)).isEqualTo(1L);
            assertThat(count("""
                    select count(*) from catalog_variants where lower(reference) = lower(?)
                    """, LEGACY_REFERENCE)).isEqualTo(1L);
            assertThat(count("""
                    select count(*) from catalog_products where source = 'XBZ' and lower(reference) = lower(?)
                    """, XBZ_GROUP)).isEqualTo(1L);
            assertThat(count("""
                    select count(*) from catalog_variants where external_code = ?
                    """, XBZ_CODE)).isEqualTo(1L);
            assertThat(count("""
                    select count(*) from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    where cv.company_id = ? and v.external_code = ?
                    """, fixture.company(), XBZ_CODE)).isEqualTo(1L);

            assertThat(count("""
                    select count(*) from order_items where catalog_variant_id is null
                    """)).isZero();
            assertThat(count("""
                    select count(*) from (
                        select owner_company_id, lower(reference) from catalog_products
                        where source = 'MANUAL' group by 1, 2 having count(*) > 1
                    ) duplicated
                    """)).isZero();
            assertThat(count("""
                    select count(*) from (
                        select lower(reference) from catalog_products
                        where source = 'XBZ' group by 1 having count(*) > 1
                    ) duplicated
                    """)).isZero();
            assertThat(count("""
                    select count(*) from (
                        select external_code from catalog_variants
                        where external_code is not null group by 1 having count(*) > 1
                    ) duplicated
                    """)).isZero();
            assertThat(count("""
                    select count(*) from catalog_company_products cp
                    join catalog_products p on p.id = cp.product_id
                    where p.source = 'MANUAL' and p.owner_company_id <> cp.company_id
                    """)).isZero();

            assertThat(count("""
                    select count(*) from catalog_company_products cp
                    join catalog_products p on p.id = cp.product_id
                    where p.source = 'MANUAL' and p.owner_company_id = ?
                    """, fixture.company())).isEqualTo(count("""
                    select count(*) from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    join catalog_products p on p.id = v.product_id
                    where p.source = 'MANUAL' and cv.company_id = ?
                    """, fixture.company()));
        } finally {
            jdbc.update("delete from catalog_company_variants where variant_id in " +
                    "(select id from catalog_variants where external_code = ?)", XBZ_CODE);
            jdbc.update("delete from catalog_company_products where product_id in " +
                    "(select id from catalog_products where reference = ? and source = 'XBZ')", XBZ_GROUP);
            jdbc.update("delete from catalog_variants where external_code = ?", XBZ_CODE);
            jdbc.update("delete from catalog_products where reference = ? and source = 'XBZ'", XBZ_GROUP);
            jdbc.update("delete from xbz_company_variant where codigo_xbz = ?", XBZ_CODE);
            jdbc.update("delete from xbz_catalog_variant where codigo_xbz = ?", XBZ_CODE);
            jdbc.update("delete from xbz_catalog_product where codigo_amigavel = ?", XBZ_GROUP);
            jdbc.update("""
                    delete from catalog_company_variants where variant_id in (
                        select v.id from catalog_variants v join catalog_products p on p.id = v.product_id
                        where p.source = 'MANUAL' and p.reference = ? and p.owner_company_id = ?)
                    """, LEGACY_REFERENCE, fixture.company());
            jdbc.update("""
                    delete from catalog_company_products where product_id in (
                        select id from catalog_products
                        where source = 'MANUAL' and reference = ? and owner_company_id = ?)
                    """, LEGACY_REFERENCE, fixture.company());
            jdbc.update("""
                    delete from catalog_variants where product_id in (
                        select id from catalog_products
                        where source = 'MANUAL' and reference = ? and owner_company_id = ?)
                    """, LEGACY_REFERENCE, fixture.company());
            jdbc.update("""
                    delete from catalog_products
                    where source = 'MANUAL' and reference = ? and owner_company_id = ?
                    """, LEGACY_REFERENCE, fixture.company());
            jdbc.update("delete from products where lower(reference) = lower(?) and company_id = ?",
                    LEGACY_REFERENCE, fixture.company());
        }
    }

    private void backfill() {
        var populator = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V20__backfill_catalog_data.sql"));
        populator.setContinueOnError(false);
        populator.execute(dataSource);
    }

    private Long manualVariant(String externalCode) {
        return jdbc.queryForObject("select id from catalog_variants where external_code = ?", Long.class,
                externalCode);
    }

    private long count(String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        return value == null ? 0 : value;
    }
}
