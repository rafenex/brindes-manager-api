package br.com.rafael.brindesmanager.service;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
public class LojaIntegradaClient {
    public enum Outcome { CONNECTED, REJECTED, RATE_LIMITED, UNAVAILABLE }

    private static final URI PRODUCTS = URI.create("https://api.awsli.com.br/v1/produto");
    private final HttpClient http;

    public LojaIntegradaClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build());
    }

    LojaIntegradaClient(HttpClient http) {
        this.http = http;
    }

    public Outcome test(String token) {
        if (!System.getProperty("jdk.httpclient.HttpClient.log", "").isBlank()
                || System.getProperty("javax.net.debug") != null
                || Boolean.getBoolean("jdk.internal.httpclient.debug")
                || Boolean.getBoolean("jdk.httpclient.enableAllMethodRetry")
                || !Boolean.getBoolean("jdk.httpclient.disableRetryConnect")
                || !"1".equals(System.getProperty("jdk.httpclient.redirects.retrylimit"))) {
            return Outcome.UNAVAILABLE;
        }
        try {
            var request = HttpRequest.newBuilder(PRODUCTS).timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Basic " + token)
                    .header("Accept", "application/json")
                    .GET().build();
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return switch (status) {
                case 200 -> Outcome.CONNECTED;
                case 401, 403 -> Outcome.REJECTED;
                case 429 -> Outcome.RATE_LIMITED;
                default -> Outcome.UNAVAILABLE;
            };
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Outcome.UNAVAILABLE;
        } catch (IOException | IllegalArgumentException exception) {
            return Outcome.UNAVAILABLE;
        }
    }
}
