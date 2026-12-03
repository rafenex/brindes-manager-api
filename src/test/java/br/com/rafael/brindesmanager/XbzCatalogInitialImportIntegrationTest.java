package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class XbzCatalogInitialImportIntegrationTest extends XbzCatalogTestFixtures {
    @Test
    void importsWithCommittedReservationAndPreservesOriginalValues(CapturedOutput output) {
        var tenant = tenant();
        simulator.onRequest = () -> assertThat(jdbc.queryForObject(
                "select count(*) from xbz_request_reservations where company_id = ?", Long.class, tenant.company())).isPositive();
        simulator.body = simulator.body.replace("\n]", ",{\"CodigoXbz\":\"003\",\"CodigoAmigavel\":\"BOLSA\",\"Nome\":\"Bolsa\"}\n]");
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(200);
        assertThat(simulator.calls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ?
                """, Long.class, tenant.company())).isEqualTo(3L);
        assertThat(jdbc.queryForObject("""
                select cv.source_stock from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = '001'
                """, Long.class, tenant.company())).isEqualTo(-5);
        assertThat(jdbc.queryForObject("""
                select cv.source_price from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.external_code = '001'
                """, java.math.BigDecimal.class, tenant.company())).isEqualByComparingTo("12.34");
        assertThat(jdbc.queryForObject("""
                select v.height from catalog_variants v where v.external_code = '001'
                """, java.math.BigDecimal.class)).isEqualByComparingTo("8.25");
        assertThat(jdbc.queryForObject("""
                select count(*) from xbz_company_variant where company_id = ?
                """, Long.class, tenant.company())).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from xbz_catalog_sync where company_id = ?
                """, Long.class, tenant.company())).isZero();
        var formerTestRoute = call(tenant.user(), HttpMethod.POST, tenant.path() + "/test", null, String.class);
        assertThat(formerTestRoute.getStatusCode().is4xxClientError()).isTrue();
        assertThat(simulator.calls.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from xbz_request_reservations where company_id = ?",
                Integer.class, tenant.company())).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("catalog-fictional-secret", "99000000000999", "Caneca branca");
    }

    @Test
    void invalidFirstResponseDoesNotPublish() {
        var tenant = tenant();
        simulator.body = "[]";
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
        assertThat(jdbc.queryForObject("select last_success_at from catalog_syncs where company_id = ?",
                java.time.OffsetDateTime.class, tenant.company())).isNull();
    }
}
