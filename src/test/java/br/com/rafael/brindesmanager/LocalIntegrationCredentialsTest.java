package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient;
import br.com.rafael.brindesmanager.service.XbzCatalogScheduler;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

@ActiveProfiles("local")
@TestPropertySource(properties = {
        "app.local.test-admin-email=test-company-022@example.test",
        "app.xbz.catalog.auto-sync-enabled=true",
        "app.xbz.authentication-cnpj=99000000000999",
        "app.xbz.token=fictional-local-xbz",
        "app.loja-integrada.token=fictional-local-loja",
        "app.loja-integrada.expires-on=2099-12-31"
})
class LocalIntegrationCredentialsTest extends XbzCatalogTestFixtures {
    private static final String XBZ = "/api/integrations/xbz";
    private static final String LOJA = "/api/integrations/loja-integrada";

    @Autowired private ApplicationContext context;
    @Autowired private XbzCredentialCipher cipher;
    @MockitoBean private LojaIntegradaClient lojaClient;

    @Test
    void ignoresFormerBootstrapPropertiesAndKeepsIndependentCredentialLifecycles() {
        assertThat(context.getBeansOfType(XbzCatalogScheduler.class)).isEmpty();
        var other = register();
        var owner = register("Test-Company-022@example.test");
        long ownerCompany = company(owner);
        long otherCompany = company(other);
        trackCatalogCompany(ownerCompany);
        trackCatalogCompany(otherCompany);

        try {
            for (var account : new AuthResponse[]{owner, other}) {
                assertThat(read(account, XBZ).path("supplierId").isNull()).isTrue();
                assertThat(read(account, LOJA).path("configured").asBoolean()).isFalse();
                assertThat(read(account, PATH)).isEmpty();
            }

            save(owner, "saved-xbz", "saved-loja");
            var xbz = read(owner, XBZ);
            long ownerSupplier = xbz.path("supplierId").asLong();
            assertThat(ownerSupplier).isPositive();
            assertThat(xbz.path("settings").path("hasToken").asBoolean()).isTrue();
            assertThat(xbz.toString()).doesNotContain("saved-xbz", "fictional-local-xbz");
            assertThat(read(owner, LOJA).path("expiresOn").isNull()).isTrue();
            assertThat(read(owner, PATH).findValuesAsText("integrationType")).containsExactly("XBZ");
            assertThat(call(other, HttpMethod.GET, PATH + "/" + ownerSupplier + "/xbz", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertStored(ownerCompany, ownerSupplier, "saved-xbz", "saved-loja");
            assertThat(simulator.calls.get()).isZero();
            verifyNoInteractions(lojaClient);

            var tenant = new Tenant(owner, ownerCompany, ownerSupplier);
            assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(simulator.calls.get()).isEqualTo(1);
            save(owner, "rotated-xbz", "rotated-loja");
            save(other, "other-xbz", "other-loja");
            long otherSupplier = read(other, XBZ).path("supplierId").asLong();
            assertThat(otherSupplier).isNotEqualTo(ownerSupplier);
            assertStored(ownerCompany, ownerSupplier, "rotated-xbz", "rotated-loja");
            assertStored(otherCompany, otherSupplier, "other-xbz", "other-loja");

            assertThat(call(owner, HttpMethod.DELETE, XBZ, null, Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(call(owner, HttpMethod.DELETE, LOJA, null, Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
            assertThat(read(owner, XBZ).path("settings").path("hasToken").asBoolean()).isFalse();
            assertThat(read(owner, LOJA).path("configured").asBoolean()).isFalse();
            assertThat(read(owner, PATH).findValuesAsText("integrationType")).containsExactly("XBZ");
            assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertStored(otherCompany, otherSupplier, "other-xbz", "other-loja");

            assertThat(simulator.calls.get()).isEqualTo(1);
            verifyNoInteractions(lojaClient);
        } finally {
            jdbc.update("delete from loja_integrada_settings where company_id in (?, ?)", ownerCompany, otherCompany);
        }
    }

    private JsonNode read(AuthResponse owner, String path) {
        var response = call(owner, HttpMethod.GET, path, null, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private void save(AuthResponse owner, String xbzToken, String lojaToken) {
        assertThat(call(owner, HttpMethod.PUT, XBZ, Map.of("authenticationCnpj", "99000000000999", "token", xbzToken),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(owner, HttpMethod.PUT, LOJA, Map.of("token", lojaToken), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void assertStored(long company, long supplier, String xbzToken, String lojaToken) {
        String xbz = jdbc.queryForObject("select token from xbz_settings where company_id = ?", String.class, company);
        String loja = jdbc.queryForObject("select encrypted_token from loja_integrada_settings where company_id = ?", String.class, company);
        assertThat(xbz).startsWith("v1.").doesNotContain(xbzToken);
        assertThat(loja).startsWith("v1.").doesNotContain(lojaToken);
        assertThat(cipher.decrypt(xbz, company, supplier, "token")).isEqualTo(xbzToken);
        assertThat(cipher.decrypt(loja, company, 0, "loja-integrada.personal-token")).isEqualTo(lojaToken);
    }
}
