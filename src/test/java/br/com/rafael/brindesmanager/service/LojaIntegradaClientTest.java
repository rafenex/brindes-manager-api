package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class LojaIntegradaClientTest {
    @Test
    void readsRetryAfterInSecondsOrHttpDate() {
        var now = java.time.Instant.parse("2026-12-03T15:00:00Z");
        assertThat(LojaRequestGate.retrySeconds("23", now)).isEqualTo(23);
        assertThat(LojaRequestGate.retrySeconds("Thu, 3 Dec 2026 15:00:22 GMT", now)).isEqualTo(23);
        assertThat(LojaRequestGate.retrySeconds(null, now)).isEqualTo(60);
    }
    @ParameterizedTest
    @CsvSource({"400", "409", "422"})
    void logsOriginalPublicationErrorWithoutCredentials(int status, CapturedOutput output) throws Exception {
        HttpClient http = mock(HttpClient.class);
        @SuppressWarnings("unchecked")
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn("""
                {"erro":{"variacoes":["A grade nao pertence ao pai"],"token":"credencial-extra"},
                "debug":"opaque-test-token","authorization":"Basic outra-credencial","chave_api":"api-secreta"}
                """.getBytes(StandardCharsets.UTF_8));
        when(http.send(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(response);

        var client = new LojaIntegradaClient(http, new ObjectMapper());
        assertThatThrownBy(() -> client.publicationRequest("opaque-test-token", "POST", "/v1/produto",
                null, "criar variação")).isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
        assertThat(output.getAll()).contains("HTTP " + status, "corpo={", "A grade nao pertence ao pai", "[oculto]")
                .doesNotContain("opaque-test-token", "credencial-extra", "outra-credencial", "api-secreta");
        verify(http).send(any(), any());
    }

    @Test
    void sendsPublicationToTheFixedHostAndDoesNotRetryTheRemoteLimit() throws Exception {
        HttpClient http = mock(HttpClient.class);
        @SuppressWarnings("unchecked")
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(429);
        when(http.send(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(response);
        var mapper = new ObjectMapper();
        var client = new LojaIntegradaClient(http, mapper);

        assertThatThrownBy(() -> client.publicationRequest("opaque-test-token", "POST", "/v1/produto",
                mapper.createObjectNode().put("sku", "V1"), "criar produto"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode().value()).isEqualTo(429));

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().method()).isEqualTo("POST");
        assertThat(request.getValue().uri()).isEqualTo(URI.create("https://api.awsli.com.br/v1/produto"));
        assertThat(request.getValue().headers().firstValue("Authorization")).contains("Basic opaque-test-token");
        assertThat(request.getValue().headers().firstValue("Content-Type")).contains("application/json");
    }

    @Test
    void doesNotDispatchWhenTransportRetriesAreAllowed() {
        HttpClient http = mock(HttpClient.class);
        String property = "jdk.httpclient.disableRetryConnect";
        String original = System.getProperty(property);
        try {
            System.setProperty(property, "false");
            assertThat(new LojaIntegradaClient(http, new com.fasterxml.jackson.databind.ObjectMapper()).test("opaque-test-credential")).isEqualTo(LojaIntegradaClient.Outcome.UNAVAILABLE);
            verifyNoInteractions(http);
        } finally {
            if (original == null) System.clearProperty(property);
            else System.setProperty(property, original);
        }
    }

    @ParameterizedTest
    @CsvSource({"200,CONNECTED", "401,REJECTED", "403,REJECTED", "429,RATE_LIMITED", "302,UNAVAILABLE", "500,UNAVAILABLE"})
    void usesOnlyTheDocumentedReadRequest(int status, LojaIntegradaClient.Outcome expected) throws Exception {
        HttpClient http = mock(HttpClient.class);
        @SuppressWarnings("unchecked")
        HttpResponse<Void> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(http.send(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<Void>>any()))
                .thenReturn(response);

        assertThat(new LojaIntegradaClient(http, new com.fasterxml.jackson.databind.ObjectMapper()).test("opaque-test-credential==")).isEqualTo(expected);

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().method()).isEqualTo("GET");
        assertThat(request.getValue().uri()).isEqualTo(URI.create("https://api.awsli.com.br/v1/produto"));
        assertThat(request.getValue().headers().firstValue("Authorization"))
                .contains("Basic opaque-test-credential==");
    }
}
