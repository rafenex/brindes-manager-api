package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import br.com.rafael.brindesmanager.service.XbzCatalogScheduler;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("local")
@TestPropertySource(properties = {
        "app.local.test-admin-email=test-company-022@example.test",
        "app.xbz.catalog.auto-sync-enabled=true",
        "app.xbz.authentication-cnpj=99000000000999",
        "app.xbz.token=fictional-local-xbz"
})
class LocalIntegrationCredentialsTest extends XbzCatalogTestFixtures {
    private static final String XBZ = "/api/integrations/xbz";

    @Autowired private ApplicationContext context;
    @Autowired private XbzCredentialCipher cipher;

    @Test
    void ignoresFormerBootstrapPropertiesAndKeepsIndependentCredentialLifecycles() {
        assertThat(context.getBeansOfType(XbzCatalogScheduler.class)).isEmpty();
        var other = register();
        var owner = register("Test-Company-022@example.test");
        long ownerCompany = company(owner);
        long otherCompany = company(other);
        trackCatalogCompany(ownerCompany);
        trackCatalogCompany(otherCompany);

        for (var account : new AuthResponse[]{owner, other}) {
            assertThat(read(account, XBZ).path("supplierId").isNull()).isTrue();
            assertThat(read(account, PATH)).isEmpty();
        }

        save(owner, "saved-xbz");
        var xbz = read(owner, XBZ);
        long ownerSupplier = xbz.path("supplierId").asLong();
        assertThat(ownerSupplier).isPositive();
        assertThat(xbz.path("settings").path("hasToken").asBoolean()).isTrue();
        assertThat(xbz.toString()).doesNotContain("saved-xbz", "fictional-local-xbz");
        assertThat(read(owner, PATH).findValuesAsText("integrationType")).containsExactly("XBZ");
        assertThat(call(other, HttpMethod.GET, PATH + "/" + ownerSupplier + "/xbz", null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertStored(ownerCompany, ownerSupplier, "saved-xbz");
        assertThat(simulator.calls.get()).isZero();

        var tenant = new Tenant(owner, ownerCompany, ownerSupplier);
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(simulator.calls.get()).isEqualTo(1);
        save(owner, "rotated-xbz");
        save(other, "other-xbz");
        long otherSupplier = read(other, XBZ).path("supplierId").asLong();
        assertThat(otherSupplier).isNotEqualTo(ownerSupplier);
        assertStored(ownerCompany, ownerSupplier, "rotated-xbz");
        assertStored(otherCompany, otherSupplier, "other-xbz");

        assertThat(call(owner, HttpMethod.DELETE, XBZ, null, Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(read(owner, XBZ).path("settings").path("hasToken").asBoolean()).isFalse();
        assertThat(read(owner, PATH).findValuesAsText("integrationType")).containsExactly("XBZ");
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertStored(otherCompany, otherSupplier, "other-xbz");

        assertThat(simulator.calls.get()).isEqualTo(1);
    }

    private JsonNode read(AuthResponse owner, String path) {
        var response = call(owner, HttpMethod.GET, path, null, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private void save(AuthResponse owner, String xbzToken) {
        assertThat(call(owner, HttpMethod.PUT, XBZ, Map.of("authenticationCnpj", "99000000000999", "token", xbzToken),
                JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void assertStored(long company, long supplier, String xbzToken) {
        String xbz = jdbc.queryForObject("select token from xbz_settings where company_id = ?", String.class, company);
        assertThat(xbz).startsWith("v1.").doesNotContain(xbzToken);
        assertThat(cipher.decrypt(xbz, company, supplier, "token")).isEqualTo(xbzToken);
    }
}
