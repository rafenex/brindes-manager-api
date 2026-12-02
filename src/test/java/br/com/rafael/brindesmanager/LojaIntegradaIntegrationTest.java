package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class LojaIntegradaIntegrationTest extends SupplierIntegrationSupport {
    private static final String ROUTE = "/api/integrations/loja-integrada";
    private static final String TOKEN = "fictional-loja-token-testing-019";

    private record TestSettings(String token, String expiresOn) {
        @Override
        public String toString() {
            return "Loja Integrada test request";
        }
    }

    @DynamicPropertySource
    static void credentials(DynamicPropertyRegistry registry) {
        registry.add("APP_XBZ_ENCRYPTION_KEY", () -> XbzCredentialCipherTest.TEST_KEY);
    }

    @MockitoBean
    private LojaIntegradaClient client;

    private final List<Long> testCompanies = new ArrayList<>();

    @Override
    public AuthResponse register() {
        var user = super.register();
        testCompanies.add(company(user));
        return user;
    }

    @AfterEach
    void removeLojaIntegradaFixtures() {
        for (long company : testCompanies) {
            jdbc.update("delete from loja_integrada_settings where company_id = ?", company);
        }
    }

    @Test
    void storesTestsReplacesAndRemovesOnlyTheCurrentCompanyCredential(CapturedOutput output) {
        var owner = register();
        var other = register();
        when(client.test(TOKEN)).thenReturn(LojaIntegradaClient.Outcome.CONNECTED);
        when(client.test("rotated-test-token")).thenReturn(LojaIntegradaClient.Outcome.REJECTED);
        LocalDate today = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
        var saved = call(owner, HttpMethod.PUT, ROUTE,
                new TestSettings(TOKEN, today.toString()), JsonNode.class);
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saved.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(saved.getBody().path("validity").asText()).isEqualTo("WITHIN_DATE");
        assertThat(saved.getBody().toString()).doesNotContain(TOKEN, "encryptedToken");
        String stored = jdbc.queryForObject("select encrypted_token from loja_integrada_settings where company_id = ?",
                String.class, company(owner));
        assertThat(stored).startsWith("v1.").doesNotContain(TOKEN);
        assertThat(call(other, HttpMethod.GET, ROUTE, null, JsonNode.class)
                .getBody().path("configured").asBoolean()).isFalse();
        assertThat(call(other, HttpMethod.POST, ROUTE + "/test", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        var tested = call(owner, HttpMethod.POST, ROUTE + "/test", null, JsonNode.class);
        assertThat(tested.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(tested.getBody().path("lastTest").asText()).isEqualTo("CONNECTED");
        assertThat(tested.getBody().path("lastTestAt").isTextual()).isTrue();
        assertThat(tested.getBody().toString()).doesNotContain(TOKEN, stored);
        assertThat(call(owner, HttpMethod.GET, ROUTE, null, JsonNode.class).getBody())
                .isEqualTo(tested.getBody());

        var rotated = call(owner, HttpMethod.PUT, ROUTE, new TestSettings("rotated-test-token", null), JsonNode.class);
        assertThat(rotated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rotated.getBody().path("lastTest").isNull()).isTrue();
        assertThat(rotated.getBody().path("validity").asText()).isEqualTo("UNKNOWN");
        assertThat(call(owner, HttpMethod.POST, ROUTE + "/test", null, JsonNode.class)
                .getBody().path("lastTest").asText()).isEqualTo("REJECTED");
        assertThat(call(other, HttpMethod.DELETE, ROUTE, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(owner, HttpMethod.GET, ROUTE, null, JsonNode.class)
                .getBody().path("configured").asBoolean()).isTrue();
        assertThat(call(owner, HttpMethod.DELETE, ROUTE, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(owner, HttpMethod.GET, ROUTE, null, JsonNode.class)
                .getBody().path("configured").asBoolean()).isFalse();
        assertThat(output.getAll()).doesNotContain(TOKEN, "rotated-test-token");
    }

    @Test
    void rejectsUnauthorizedRequestsAndSkipsExpiredOrAbsentCredentials(CapturedOutput output) {
        var owner = register();
        var regular = asRegularUser(register());
        for (var method : new HttpMethod[]{HttpMethod.GET, HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.POST}) {
            String path = method.equals(HttpMethod.POST) ? ROUTE + "/test" : ROUTE;
            assertThat(call(null, method, path, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(call(regular, method, path, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
        }
        assertThat(call(owner, HttpMethod.POST, ROUTE + "/test", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(call(owner, HttpMethod.PUT, ROUTE, new TestSettings("invalid private-marker", null), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var expired = call(owner, HttpMethod.PUT, ROUTE, new TestSettings(TOKEN, "2000-01-01"), JsonNode.class);
        assertThat(expired.getBody().path("validity").asText()).isEqualTo("EXPIRED");
        assertThat(call(owner, HttpMethod.POST, ROUTE + "/test", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        verifyNoInteractions(client);
        assertThat(output.getAll()).doesNotContain("invalid private-marker", TOKEN);
    }
}
