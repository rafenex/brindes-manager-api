package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class XbzSettingsIntegrationTest extends SupplierIntegrationSupport {

    private final ArrayList<Long> fixtures = new ArrayList<>();

    @DynamicPropertySource
    static void key(DynamicPropertyRegistry registry) {
        registry.add("APP_XBZ_ENCRYPTION_KEY", () -> XbzCredentialCipherTest.TEST_KEY);
    }

    @AfterEach
    void cleanSettings() {
        fixtures.forEach(id -> jdbc.update("delete from xbz_settings where supplier_id = ?", id));
    }

    @Test
    void savesAndUpdatesEncryptedCredentialsOnlyForEligibleCompanyAdmin() {
        var owner = register();
        long id = seed(company(owner), "XBZ", "XBZ", true);
        fixtures.add(id);
        String path = PATH + "/" + id + "/xbz";
        assertThat(call(owner, HttpMethod.GET, path, null, String.class).getBody()).contains("\"hasToken\":false");
        assertThat(put(owner, path, "")).isEqualTo(400);
        assertThat(put(owner, path, "fictitious-token")).isEqualTo(200);

        var stored = jdbc.queryForMap("select authentication_cnpj, token from xbz_settings where supplier_id = ?", id);
        assertThat(stored.values()).allSatisfy(value -> assertThat(value.toString()).startsWith("v1.")
                .doesNotContain("fictitious-token", "00000000000001"));
        assertThat(call(owner, HttpMethod.GET, path, null, String.class).getBody())
                .contains("00000000000001", "\"hasToken\":true").doesNotContain("fictitious-token", "\"token\":");

        assertThat(put(owner, path, "")).isEqualTo(200);
        assertThat(jdbc.queryForObject("select token from xbz_settings where supplier_id = ?", String.class, id))
                .isEqualTo(stored.get("token"));
        assertThat(put(owner, path, "replacement")).isEqualTo(200);
        assertThat(jdbc.queryForObject("select token from xbz_settings where supplier_id = ?", String.class, id))
                .isNotEqualTo(stored.get("token"));

        var other = register();
        assertThat(call(other, HttpMethod.GET, path, null, String.class).getStatusCode().value()).isEqualTo(404);
        assertThat(put(other, path, "other")).isEqualTo(404);
        var regular = asRegularUser(owner);
        assertThat(call(regular, HttpMethod.GET, path, null, String.class).getStatusCode().value()).isEqualTo(403);
        assertThat(put(regular, path, "regular")).isEqualTo(403);
        assertThat(call(regular, HttpMethod.POST, path + "/catalog/sync", null, String.class).getStatusCode().value()).isEqualTo(403);
        jdbc.update("update app_users set role = 'ADMIN' where id = ?", owner.userId());
        jdbc.update("update suppliers set active = false where id = ?", id);
        assertThat(call(owner, HttpMethod.GET, path, null, String.class).getStatusCode().value()).isEqualTo(409);
        assertThat(call(owner, HttpMethod.POST, path + "/catalog/sync", null, String.class).getStatusCode().value()).isEqualTo(409);
        jdbc.update("update suppliers set active = true where id = ?", id);
        assertThat(call(owner, HttpMethod.GET, path, null, String.class).getBody()).contains("\"hasToken\":true");
    }

    private int put(AuthResponse user, String path, String token) {
        return call(user, HttpMethod.PUT, path, Map.of("authenticationCnpj", "00000000000001", "token", token),
                String.class).getStatusCode().value();
    }
}
