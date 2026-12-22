package br.com.rafael.brindesmanager;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class IntegrationStatusIntegrationTest extends XbzCatalogTestFixtures {
    private static final String WARNINGS = "/api/integrations/warnings";
    private static final String XBZ = "/api/integrations/xbz";

    @Test
    void readsXbzIntegrationWithAnAdminJwtAndRejectsRegularUsers() {
        var admin = register();
        var regular = asRegularUser(register());
        assertThat(call(admin, HttpMethod.GET, XBZ, null, JsonNode.class).getStatusCode())
                .as(XBZ).isEqualTo(HttpStatus.OK);
        assertThat(call(regular, HttpMethod.GET, XBZ, null, String.class).getStatusCode())
                .as(XBZ).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(simulator.calls.get()).isZero();
    }

    @Test
    void provisionsCompanySuppliersAndShowsOnlyKnownFailures() {
        var owner = register();
        long company = company(owner);
        trackCatalogCompany(company);
        var other = register();
        var configured = call(owner, HttpMethod.PUT, XBZ,
                Map.of("authenticationCnpj", "99000000000999", "token", "fictional-022-token"), JsonNode.class);
        assertThat(configured.getStatusCode()).isEqualTo(HttpStatus.OK);
        long supplier = configured.getBody().path("supplierId").asLong();
        assertThat(supplier).isPositive();
        var xbz = new Tenant(owner, company, supplier);
        assertThat(configured.getBody().toString()).doesNotContain("fictional-022-token");
        assertThat(call(other, HttpMethod.GET, XBZ, null, JsonNode.class).getBody().path("supplierId").isNull()).isTrue();

        assertThat(call(xbz.user(), HttpMethod.GET, PATH, null, JsonNode.class).getBody().findValuesAsText("integrationType"))
                .containsExactly("XBZ");
        assertThat(warnings(xbz.user())).isEmpty();
        assertThat(warnings(other)).isEmpty();
        for (String path : new String[]{"/api/customers", "/api/orders", "/api/products", "/api/catalog", PATH, XBZ}) {
            assertThat(call(owner, HttpMethod.GET, path, null, JsonNode.class).getStatusCode())
                    .as(path).isEqualTo(HttpStatus.OK);
        }
        assertThat(simulator.calls.get()).isZero();

        simulator.status = 503;
        assertThat(sync(xbz).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(warnings(xbz.user()).toString()).contains("sincronização XBZ falhou");
        assertThat(simulator.calls.get()).isEqualTo(1);

        simulator.status = 200;
        assertThat(sync(xbz).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(warnings(xbz.user()).toString()).doesNotContain("sincronização XBZ falhou");
        assertThat(warnings(xbz.user())).isEmpty();
        assertThat(simulator.calls.get()).isEqualTo(2);
    }

    private JsonNode warnings(br.com.rafael.brindesmanager.dto.response.AuthResponse account) {
        var result = call(account, HttpMethod.GET, WARNINGS, null, JsonNode.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        return result.getBody();
    }
}
