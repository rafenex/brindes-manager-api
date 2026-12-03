package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.LojaIntegradaClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IntegrationStatusIntegrationTest extends XbzCatalogTestFixtures {
    private static final String WARNINGS = "/api/integrations/warnings";
    private static final String XBZ = "/api/integrations/xbz";
    private static final String LOJA = "/api/integrations/loja-integrada";

    @MockitoBean
    private LojaIntegradaClient lojaClient;

    @Test
    void readsBothIntegrationsWithAnAdminJwtAndRejectsRegularUsers() {
        var admin = register();
        var regular = asRegularUser(register());
        for (String path : new String[]{XBZ, LOJA}) {
            assertThat(call(admin, HttpMethod.GET, path, null, JsonNode.class).getStatusCode())
                    .as(path).isEqualTo(HttpStatus.OK);
            assertThat(call(regular, HttpMethod.GET, path, null, String.class).getStatusCode())
                    .as(path).isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(simulator.calls.get()).isZero();
        verifyNoInteractions(lojaClient);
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

        try {
            assertThat(call(xbz.user(), HttpMethod.PUT, LOJA,
                    Map.of("token", "fictional-loja-022", "expiresOn", "2000-01-01"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(call(xbz.user(), HttpMethod.GET, PATH, null, JsonNode.class).getBody().findValuesAsText("integrationType"))
                    .containsExactly("XBZ");
            assertThat(warnings(xbz.user()).toString()).contains("expirou");
            assertThat(warnings(other)).isEmpty();
            for (String path : new String[]{"/api/customers", "/api/orders", "/api/products", "/api/catalog", PATH, XBZ, LOJA}) {
                assertThat(call(owner, HttpMethod.GET, path, null, JsonNode.class).getStatusCode())
                        .as(path).isEqualTo(HttpStatus.OK);
            }
            verifyNoInteractions(lojaClient);
            assertThat(simulator.calls.get()).isZero();

            simulator.status = 503;
            assertThat(sync(xbz).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(warnings(xbz.user()).toString()).contains("sincronização XBZ falhou", "expirou");
            assertThat(simulator.calls.get()).isEqualTo(1);

            simulator.status = 200;
            assertThat(sync(xbz).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(warnings(xbz.user()).toString()).doesNotContain("sincronização XBZ falhou");
            assertThat(call(xbz.user(), HttpMethod.PUT, LOJA, Map.of("expiresOn", "2099-12-31"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(warnings(xbz.user())).isEmpty();
            assertThat(simulator.calls.get()).isEqualTo(2);

            when(lojaClient.test("fictional-loja-022")).thenReturn(LojaIntegradaClient.Outcome.REJECTED);
            assertThat(call(owner, HttpMethod.POST, LOJA + "/test", null, JsonNode.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            assertThat(warnings(owner).toString()).contains("recusou a credencial");
            assertThat(warnings(other)).isEmpty();
            assertThat(call(owner, HttpMethod.PUT, LOJA, Map.of("token", "fictional-loja-rotated"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(warnings(owner)).isEmpty();
        } finally {
            jdbc.update("delete from loja_integrada_settings where company_id = ?", xbz.company());
        }
    }

    private JsonNode warnings(br.com.rafael.brindesmanager.dto.response.AuthResponse account) {
        var result = call(account, HttpMethod.GET, WARNINGS, null, JsonNode.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        return result.getBody();
    }
}
