package br.com.rafael.brindesmanager.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class XbzClient {

    public enum Outcome { CONNECTED, AUTHENTICATION_REJECTED, ACCESS_DENIED_OR_QUOTA, PROVIDER_ERROR, COMMUNICATION_ERROR }

    private static final Logger log = LoggerFactory.getLogger(XbzClient.class);
    private final HttpClient client;
    private final URI endpoint;
    private final Duration timeout;

    public XbzClient(HttpClient client, URI endpoint, Duration timeout) {
        this.client = client;
        this.endpoint = endpoint;
        this.timeout = timeout;
    }

    void requireAvailable() {
        // The JDK's transport logger can record the full request target.
        if (!System.getProperty("jdk.httpclient.HttpClient.log", "").isBlank()
                || System.getProperty("javax.net.debug") != null
                || Boolean.getBoolean("jdk.internal.httpclient.debug")
                || Boolean.getBoolean("jdk.internal.httpclient.websocket.debug")
                || Boolean.getBoolean("jdk.internal.httpclient.hpack.debug")
                || Boolean.getBoolean("jdk.httpclient.enableAllMethodRetry")
                || !Boolean.getBoolean("jdk.httpclient.disableRetryConnect")
                || !"1".equals(System.getProperty("jdk.httpclient.redirects.retrylimit"))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cliente XBZ indisponível");
        }
    }

    Outcome test(XbzSettingsService.Credentials credentials) {
        long started = System.nanoTime();
        try {
            URI uri = UriComponentsBuilder.fromUri(endpoint).queryParam("cnpj", "{cnpj}").queryParam("token", "{token}")
                    .encode().buildAndExpand(Map.of("cnpj", credentials.cnpj(), "token", credentials.token())).toUri();
            var request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            try {
                int status = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS).statusCode();
                log.debug("XBZ GetListaDeProdutos HTTP {} em {} ms", status,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                return switch (status) {
                    case 200 -> Outcome.CONNECTED;
                    case 401 -> Outcome.AUTHENTICATION_REJECTED;
                    case 403 -> Outcome.ACCESS_DENIED_OR_QUOTA;
                    case 500 -> Outcome.PROVIDER_ERROR;
                    default -> Outcome.COMMUNICATION_ERROR;
                };
            } finally {
                pending.cancel(true);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (Exception exception) {
            // Transport failures can contain the full request URI.
        }
        log.debug("XBZ GetListaDeProdutos falha de comunicação após {} ms",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return Outcome.COMMUNICATION_ERROR;
    }
}
