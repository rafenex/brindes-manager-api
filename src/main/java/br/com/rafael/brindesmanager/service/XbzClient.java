package br.com.rafael.brindesmanager.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class XbzClient {

    public enum Outcome { CONNECTED, AUTHENTICATION_REJECTED, ACCESS_DENIED_OR_QUOTA, PROVIDER_ERROR, COMMUNICATION_ERROR }

    private static final Logger log = LoggerFactory.getLogger(XbzClient.class);
    private final HttpClient client;
    private final URI endpoint;
    private final Duration testTimeout;
    private final Duration catalogTimeout;

    public XbzClient(HttpClient client, URI endpoint, Duration timeout) {
        this(client, endpoint, timeout, timeout);
    }

    public XbzClient(HttpClient client, URI endpoint, Duration testTimeout, Duration catalogTimeout) {
        if (catalogTimeout.isZero() || catalogTimeout.isNegative()) {
            throw new IllegalArgumentException("O timeout do catálogo XBZ deve ser positivo");
        }
        this.client = client;
        this.endpoint = endpoint;
        this.testTimeout = testTimeout;
        this.catalogTimeout = catalogTimeout;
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

    record Download(Outcome outcome, XbzCatalogReader.Catalog catalog, boolean invalid) {}

    Outcome test(XbzSettingsService.Credentials credentials) {
        return exchange(credentials, testTimeout, "test", HttpResponse.BodyHandlers.discarding(), (body, progress) -> null)
                .outcome();
    }

    Download download(XbzSettingsService.Credentials credentials, XbzCatalogReader reader) {
        return exchange(credentials, catalogTimeout, "catalog", info -> info.statusCode() == 200
                        ? HttpResponse.BodySubscribers.ofInputStream()
                        : HttpResponse.BodySubscribers.replacing(InputStream.nullInputStream()),
                (body, progress) -> {
                    try (body) {
                        return reader.read(body, progress);
                    }
                });
    }

    @FunctionalInterface
    private interface CatalogBody<T> {
        XbzCatalogReader.Catalog read(T body, XbzCatalogReader.Progress progress) throws IOException;
    }

    private record Headers(int status, long receivedAt) {}

    private static final class ExchangeMetrics {
        final long started = System.nanoTime();
        final XbzCatalogReader.Progress progress = new XbzCatalogReader.Progress();
        volatile Headers headers;
        volatile long catalogStarted;
        volatile long catalogFinished;

        void log(String operation, Download result, Throwable failure) {
            Headers received = headers;
            long reading = catalogStarted;
            long finished = catalogFinished;
            long now = System.nanoTime();
            Long catalogMillis = reading == 0 ? null : millis((finished == 0 ? now : finished) - reading);
            String stage = result.outcome() == Outcome.CONNECTED ? "complete"
                    : failure == null ? "http_status"
                    : received == null ? "awaiting_headers"
                    : reading != 0 ? "catalog_read_and_parse" : "response_body";
            if (result.outcome() == Outcome.CONNECTED) {
                log.info("XBZ operation={} stage={} http_status={} headers_ms={} catalog_ms={} elapsed_ms={} bytes={} records={}",
                        operation, stage, received.status(), millis(received.receivedAt() - started),
                        catalogMillis, millis(now - started), progress.bytes, progress.records);
            } else {
                log.warn("XBZ operation={} stage={} http_status={} headers_ms={} catalog_ms={} elapsed_ms={} bytes={} records={} exception_type={} cause_type={}",
                        operation, stage, received == null ? null : received.status(),
                        received == null ? null : millis(received.receivedAt() - started),
                        catalogMillis, millis(now - started), progress.bytes, progress.records,
                        type(failure), failure == null ? null : type(failure.getCause()));
            }
        }

        private static long millis(long nanos) {
            return TimeUnit.NANOSECONDS.toMillis(nanos);
        }

        private static String type(Throwable error) {
            return error == null ? null : error.getClass().getName();
        }
    }

    private <T> Download exchange(XbzSettingsService.Credentials credentials, Duration timeout, String operation,
                                  HttpResponse.BodyHandler<T> handler, CatalogBody<T> consumer) {
        var metrics = new ExchangeMetrics();
        var task = new FutureTask<>(() -> {
            URI uri = UriComponentsBuilder.fromUri(endpoint).queryParam("cnpj", "{cnpj}").queryParam("token", "{token}")
                    .encode().buildAndExpand(Map.of("cnpj", credentials.cnpj(), "token", credentials.token())).toUri();
            var request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
            var response = client.send(request, info -> {
                metrics.headers = new Headers(info.statusCode(), System.nanoTime());
                return handler.apply(info);
            });
            int status = response.statusCode();
            if (status != 200 || "test".equals(operation)) return new Download(outcome(status), null, false);
            metrics.catalogStarted = System.nanoTime();
            try {
                return new Download(Outcome.CONNECTED, consumer.read(response.body(), metrics.progress), false);
            } finally {
                metrics.catalogFinished = System.nanoTime();
            }
        });
        Thread.startVirtualThread(task);
        Throwable failure = null;
        Download result;
        try {
            result = task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            failure = exception;
            result = new Download(Outcome.COMMUNICATION_ERROR, null, false);
        } catch (ExecutionException exception) {
            failure = exception.getCause();
            result = failure instanceof XbzCatalogReader.InvalidCatalog
                    ? new Download(null, null, true) : new Download(Outcome.COMMUNICATION_ERROR, null, false);
        } catch (TimeoutException exception) {
            failure = exception;
            result = new Download(Outcome.COMMUNICATION_ERROR, null, false);
        } finally {
            task.cancel(true);
        }
        metrics.log(operation, result, failure);
        return result;
    }

    private static Outcome outcome(int status) {
        return switch (status) {
            case 200 -> Outcome.CONNECTED;
            case 401 -> Outcome.AUTHENTICATION_REJECTED;
            case 403 -> Outcome.ACCESS_DENIED_OR_QUOTA;
            case 500 -> Outcome.PROVIDER_ERROR;
            default -> Outcome.COMMUNICATION_ERROR;
        };
    }
}
