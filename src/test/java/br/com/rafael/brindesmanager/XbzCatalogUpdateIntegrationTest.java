package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.service.XbzCatalogReader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogUpdateIntegrationTest extends XbzCatalogTestFixtures {
    @Autowired XbzCatalogSyncRepository publication;

    @Test
    void repeatedImportsAndOmissionsKeepOriginsAndCompaniesSeparate() {
        var first = tenant();
        var second = tenant();
        assertThat(sync(first).getStatusCode().value()).isEqualTo(200);
        assertThat(sync(first).getStatusCode().value()).isEqualTo(200);
        assertThat(sync(second).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_variants where external_code in ('001','002','003')
                """, Long.class)).isEqualTo(3L);
        long category = jdbc.queryForObject("""
                insert into categories(company_id, name, active, created_at)
                values (?, 'XBZ internal test', true, now()) returning id
                """, Long.class, first.company());
        jdbc.update("""
                insert into products(company_id, reference, name, base_price, active, category_id, created_at)
                values (?, 'XBZ-INTERNAL-TEST', 'Produto interno', 99.90, true, ?, now())
                """, first.company(), category);
        var internalBefore = jdbc.queryForList("select * from products where company_id = ?", first.company());
        simulator.body = """
                [{"CodigoXbz":"001","CodigoAmigavel":"NOVA","Nome":"Alterada","PrecoVenda":25.50,"QuantidadeDisponivel":21,"Peso":"194,00"},
                 {"CodigoXbz":"003","CodigoAmigavel":"BOLSA"},{"CodigoXbz":"004","CodigoAmigavel":"BOLSA"}]
                """;
        assertThat(sync(first).getBody()).contains("\"unconfirmedVariantCount\":1",
                "\"productCount\":2", "\"catalogProductCount\":3", "\"notReceivedProductCount\":1");
        assertThat(sync(first).getBody()).contains("\"unconfirmedVariantCount\":1");
        assertThat(jdbc.queryForObject("""
                select p.reference from catalog_variants v join catalog_products p on p.id = v.product_id
                where v.external_code = '001'
                """, String.class)).isEqualTo("NOVA");
        assertThat(jdbc.queryForObject("select weight_grams from catalog_variants where external_code='001'",
                java.math.BigDecimal.class)).isEqualByComparingTo("194");
        assertThat(origin(first, "002")).containsEntry("confirmation_status", "UNCONFIRMED").containsEntry("source_stock", 8L);
        assertThat(origin(first, "001")).containsEntry("source_stock", 21L);
        assertThat((java.math.BigDecimal) origin(first, "001").get("source_price")).isEqualByComparingTo("25.50");
        assertThat(origin(second, "002")).containsEntry("confirmation_status", "PRESENT");
        assertThat(origin(second, "001")).containsEntry("source_stock", -5L);
        assertThat(jdbc.queryForList("select * from products where company_id = ?", first.company())).isEqualTo(internalBefore);
        simulator.body = """
                [{"CodigoXbz":"002","CodigoAmigavel":"CANECA","Nome":"Retornou"}]
                """;
        assertThat(sync(first).getStatusCode().value()).isEqualTo(200);
        assertThat(origin(first, "002")).containsEntry("confirmation_status", "PRESENT")
                .containsEntry("stock_reported_in_latest", false).containsEntry("source_stock", 8L);
    }

    @Test
    void verifiedCompletenessChangesOnlyTheRequestingCompanyAndKeepsOriginalStock() {
        var first = tenant();
        var second = tenant();
        assertThat(sync(first).getStatusCode().value()).isEqualTo(200);
        assertThat(sync(second).getStatusCode().value()).isEqualTo(200);
        UUID attempt = UUID.randomUUID();
        assertThat(publication.acquire(first.company(), attempt)).isTrue();
        try {
            var variant = new XbzCatalogReader.Variant("001", "CANECA", null, "Caneca", null, null, null,
                    null, null, null, null, null, null, null, 4L);
            publication.publish(first.company(), first.supplier(), attempt,
                    new XbzCatalogReader.Catalog(List.of(variant), true));
        } finally {
            publication.release(first.company(), attempt);
        }
        assertThat(origin(first, "002")).containsEntry("confirmation_status", "CONFIRMED_ABSENT")
                .containsEntry("source_stock", 8L);
        assertThat(origin(second, "002")).containsEntry("confirmation_status", "PRESENT");
    }

    private java.util.Map<String, Object> origin(Tenant tenant, String code) {
        return jdbc.queryForMap("""
                select cv.confirmation_status, cv.stock_reported_in_latest, cv.source_stock, cv.source_price
                from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = ?
                """, tenant.company(), code);
    }
}
