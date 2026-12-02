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
        assertThat(jdbc.queryForObject("select count(*) from xbz_company_variant where company_id = ?", Long.class, tenant.company()))
                .isEqualTo(3L);
        assertThat(jdbc.queryForObject("select source_stock from xbz_company_variant where company_id = ? and codigo_xbz = '001'",
                Long.class, tenant.company())).isEqualTo(-5);
        assertThat(jdbc.queryForObject("select source_price from xbz_company_variant where company_id = ? and codigo_xbz = '001'",
                java.math.BigDecimal.class, tenant.company())).isEqualByComparingTo("12.34");
        assertThat(jdbc.queryForObject("select height from xbz_catalog_variant where codigo_xbz = '001'",
                java.math.BigDecimal.class)).isEqualByComparingTo("8.25");
        var connection = call(tenant.user(), HttpMethod.POST, tenant.path() + "/test", null, String.class);
        assertThat(connection.getBody()).contains("CONNECTED", "\"remaining\":22");
        assertThat(output.getAll()).doesNotContain("catalog-fictional-secret", "99000000000999", "Caneca branca");
    }

    @Test
    void invalidFirstResponseDoesNotPublish() {
        var tenant = tenant();
        simulator.body = "[]";
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
        assertThat(jdbc.queryForObject("select last_success_at from xbz_catalog_sync where company_id = ?",
                java.time.OffsetDateTime.class, tenant.company())).isNull();
    }
}
