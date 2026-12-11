package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogReconcileIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void onlyTouchesXbzVariantsOfTheCompanyThatSynchronized() {
        var first = tenant();
        var second = tenant();
        fixture(first);
        fixture(second);
        String token = first.user().token();

        simulator.body = """
                [{"CodigoXbz":"R1","CodigoAmigavel":"GRP-1","Nome":"Um","PrecoVenda":1,"QuantidadeDisponivel":1},
                 {"CodigoXbz":"R2","CodigoAmigavel":"GRP-1","Nome":"Dois","PrecoVenda":2,"QuantidadeDisponivel":2}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);

        simulator.body = """
                [{"CodigoXbz":"R1","CodigoAmigavel":"GRP-1","Nome":"Um","PrecoVenda":1,"QuantidadeDisponivel":1},
                 {"CodigoXbz":"R2","CodigoAmigavel":"GRP-1","Nome":"Dois","PrecoVenda":2,"QuantidadeDisponivel":2}]
                """;
        assertThat(sync(second).getStatusCode()).isEqualTo(HttpStatus.OK);

        createProduct(token, "MAN-1", "Manual preservado", new BigDecimal("5.00"), "Manuais");

        simulator.body = """
                [{"CodigoXbz":"R1","CodigoAmigavel":"GRP-1","Nome":"Um","PrecoVenda":1,"QuantidadeDisponivel":1}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(status(first.company(), "R1")).isEqualTo("PRESENT");
        assertThat(status(first.company(), "R2")).isEqualTo("UNCONFIRMED");
        assertThat(status(second.company(), "R1")).isEqualTo("PRESENT");
        assertThat(status(second.company(), "R2")).isEqualTo("PRESENT");

        assertThat(jdbc.queryForObject("""
                select stock_reported_in_latest from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = 'R2'
                """, Boolean.class, first.company())).isFalse();
        assertThat(jdbc.queryForObject("""
                select stock_reported_in_latest from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = 'R2'
                """, Boolean.class, second.company())).isTrue();

        assertThat(jdbc.queryForObject("""
                select confirmation_status from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.reference = 'MAN-1'
                """, String.class, first.company())).isEqualTo("PRESENT");
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products
                where owner_company_id = ? and source = 'MANUAL' and reference = 'MAN-1' and active
                """, Long.class, first.company())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.reference = 'MAN-1'
                  and cv.confirmation_status <> 'PRESENT'
                """, Long.class, first.company())).isZero();
    }

    private String status(long company, String externalCode) {
        return jdbc.queryForObject("""
                select cv.confirmation_status from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = ?
                """, String.class, company, externalCode);
    }
}
