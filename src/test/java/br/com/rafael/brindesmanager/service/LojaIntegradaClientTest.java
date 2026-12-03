package br.com.rafael.brindesmanager.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LojaIntegradaClientTest {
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
