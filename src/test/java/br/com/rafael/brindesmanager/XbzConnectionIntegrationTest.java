package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.controller.XbzSettingsController.UpdateSettings;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.service.XbzClient;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

@Import(XbzConnectionIntegrationTest.SimulatorConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class XbzConnectionIntegrationTest extends SupplierIntegrationSupport {

    @Autowired Simulator simulator;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry properties) {
        properties.add("APP_XBZ_ENCRYPTION_KEY", () -> XbzCredentialCipherTest.TEST_KEY);
        properties.add("logging.level.br.com.rafael.brindesmanager", () -> "TRACE");
        properties.add("logging.level.org.springframework.web", () -> "DEBUG");
    }

    @AfterEach
    void cleanSettings() {
        long company = simulator.company.getAndSet(0);
        if (company != 0) {
            jdbc.update("delete from catalog_syncs where company_id = ?", company);
            jdbc.update("delete from catalog_company_variants where company_id = ?", company);
            jdbc.update("delete from catalog_company_products where company_id = ?", company);
            jdbc.update("delete from catalog_variants where external_code = 'AUDIT-TEST'");
            jdbc.update("delete from catalog_products where source = 'XBZ' and reference = 'AUDIT-TEST'");
            jdbc.update("delete from xbz_settings where company_id = ?", company);
            jdbc.update("delete from xbz_request_reservations where company_id = ?", company);
        }
    }

    @Test
    void commitsBeforeDispatchAndHandlesProviderResultsWithoutLoggingSecrets(CapturedOutput output) {
        AuthResponse owner = register();
        long company = company(owner);
        simulator.company.set(company);
        long id = seed(company, "XBZ", "XBZ", true);
        String base = PATH + "/" + id + "/xbz";
        String sync = base + "/catalog/sync";

        assertThat(call(owner, HttpMethod.POST, sync, null, String.class).getStatusCode().value()).isEqualTo(409);
        assertThat(simulator.calls.get()).isZero();
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        headers.setContentType(MediaType.APPLICATION_JSON);
        var invalid = new HttpEntity<>("{\"token\":fictitiousMalformedSecret}".getBytes(StandardCharsets.UTF_8), headers);
        assertThat(http.exchange(base, HttpMethod.PUT, invalid, String.class).getStatusCode().value()).isEqualTo(400);
        assertThat(call(owner, HttpMethod.PUT, base, new UpdateSettings("90000000000999",
                "fictitious+token/&probe"), String.class).getStatusCode().value()).isEqualTo(200);

        int expected = 0;
        for (var status : List.of(200, 401, 403, 500, 404, 302, -1, -2)) {
            simulator.status.set(status);
            var response = call(owner, HttpMethod.POST, sync, null, String.class);
            assertThat(response.getStatusCode().value()).isEqualTo(status == 200 ? 200 : 502);
            assertThat(response.getBody()).doesNotContain("catalog-marker", "fictitious");
            assertThat(simulator.calls.get()).isEqualTo(++expected);
            assertThat(simulator.reservationsAtArrival.get()).isEqualTo(expected);
        }
        assertThat(simulator.query).isEqualTo("cnpj=90000000000999&token=fictitious%2Btoken%2F%26probe");
        assertThat(simulator.method).isEqualTo("GET");
        jdbc.execute("alter table xbz_request_reservations add constraint xbz_test_reservation_failure "
                + "check (company_id <> " + company + ") not valid");
        try {
            var failedReservation = call(owner, HttpMethod.POST, sync, null, String.class);
            assertThat(failedReservation.getStatusCode().value()).isEqualTo(503);
            assertThat(simulator.calls.get()).isEqualTo(expected);
        } finally {
            jdbc.execute("alter table xbz_request_reservations drop constraint xbz_test_reservation_failure");
        }
        jdbc.update("""
                insert into xbz_request_reservations(company_id, reserved_at)
                select ?, ? from generate_series(1, ?)
                """, company, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1), 24 - expected);
        var blocked = call(owner, HttpMethod.POST, sync, null, String.class);
        assertThat(blocked.getStatusCode().value()).isEqualTo(429);
        assertThat(blocked.getBody()).contains("\"remaining\":0");
        assertThat(call(owner, HttpMethod.PUT, base, new UpdateSettings("90000000000999", "fictional-replacement"),
                String.class).getBody()).contains("\"remaining\":0");
        jdbc.update("update suppliers set active = false where id = ?", id);
        long replacement = seed(company, "Outro XBZ", "XBZ", true);
        String replacementBase = PATH + "/" + replacement + "/xbz";
        assertThat(call(owner, HttpMethod.PUT, replacementBase, new UpdateSettings("90000000000999", "fictional-new-supplier"),
                String.class).getBody()).contains("\"remaining\":0");
        assertThat(call(owner, HttpMethod.POST, replacementBase + "/catalog/sync", null, String.class)
                .getStatusCode().value()).isEqualTo(429);
        assertThat(simulator.calls.get()).isEqualTo(expected);
        assertThat(output.getAll()).doesNotContain("90000000000999", "fictitious+token", "fictitious%2Btoken", "fictitiousMalformedSecret",
                "fictional-replacement", "fictional-new-supplier", "catalog-marker", "GetListaDeProdutos?");
    }

    @TestConfiguration
    static class SimulatorConfiguration {
        @Bean(destroyMethod = "close")
        Simulator xbzSimulator(JdbcTemplate jdbc) throws Exception {
            return new Simulator(jdbc);
        }

        @Bean
        @Primary
        XbzClient simulatorClient(Simulator simulator) {
            return new XbzClient(HttpClient.newBuilder().sslContext(simulator.tls)
                    .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(2)).build(),
                    simulator.endpoint(), Duration.ofSeconds(3));
        }
    }

    static final class Simulator implements AutoCloseable {
        private static final String ROUTE = "/api/clientes/GetListaDeProdutos";
        final AtomicInteger status = new AtomicInteger(200);
        final AtomicInteger calls = new AtomicInteger();
        final AtomicLong company = new AtomicLong();
        final AtomicLong reservationsAtArrival = new AtomicLong();
        final SSLContext tls;
        final HttpsServer server;
        volatile String query;
        volatile String method;

        Simulator(JdbcTemplate jdbc) throws Exception {
            tls = createTls();
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            server.createContext(ROUTE, exchange -> {
                try (exchange) {
                    method = exchange.getRequestMethod();
                    query = exchange.getRequestURI().getRawQuery();
                    reservationsAtArrival.set(jdbc.queryForObject(
                            "select count(*) from xbz_request_reservations where company_id = ?", Long.class, company.get()));
                    calls.incrementAndGet();
                    int result = status.get();
                    if (result == -2) {
                        java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofSeconds(4).toNanos());
                    }
                    if (result < 0) return;
                    if (result == 302) exchange.getResponseHeaders().set("Location", ROUTE);
                    byte[] body = """
                            [{"CodigoXbz":"AUDIT-TEST","CodigoAmigavel":"AUDIT-TEST","Nome":"catalog-marker"}]
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(result, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
        }

        URI endpoint() {
            return URI.create("https://127.0.0.1:" + server.getAddress().getPort() + ROUTE);
        }

        @Override
        public void close() {
            server.stop(0);
        }

        static SSLContext createTls() throws Exception {
            Path directory = Files.createTempDirectory("xbz-tls-");
            Path keystore = directory.resolve("simulator.p12");
            char[] password = "test-store-password".toCharArray();
            Path javaBin = Path.of(System.getProperty("java.home"), "bin");
            Path keytool = javaBin.resolve("keytool");
            if (!Files.exists(keytool)) keytool = javaBin.resolve("keytool.exe");
            try {
                var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "simulator",
                        "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "SAN=IP:127.0.0.1",
                        "-validity", "1", "-storetype", "PKCS12", "-keystore", keystore.toString(),
                        "-storepass", new String(password)).redirectErrorStream(true).start();
                process.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
                if (process.waitFor() != 0) throw new IllegalStateException("Falha no TLS do simulador");
                KeyStore store = KeyStore.getInstance("PKCS12");
                try (var input = Files.newInputStream(keystore)) {
                    store.load(input, password);
                }
                KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                keys.init(store, password);
                TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                trust.init(store);
                SSLContext context = SSLContext.getInstance("TLS");
                context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
                return context;
            } finally {
                Files.deleteIfExists(keystore);
                Files.delete(directory);
            }
        }
    }
}
