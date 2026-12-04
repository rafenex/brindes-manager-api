package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.controller.XbzSettingsController.UpdateSettings;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.service.XbzClient;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Import(XbzCatalogTestFixtures.Configuration.class)
@org.springframework.test.annotation.DirtiesContext(
        classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.BEFORE_CLASS)
public abstract class XbzCatalogTestFixtures extends SupplierIntegrationSupport {
    public static final String CATALOG = "/api/xbz/catalog";
    @Autowired protected Simulator simulator;
    private final List<Long> tenants = new ArrayList<>();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("APP_XBZ_ENCRYPTION_KEY", () -> XbzCredentialCipherTest.TEST_KEY);
        registry.add("app.xbz.catalog.timeout-seconds", () -> "4");
    }

    @BeforeEach
    void resetSimulator() throws Exception {
        try (var input = getClass().getResourceAsStream("/xbz/catalog-sanitized.json")) {
            simulator.body = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        simulator.status = 200;
        simulator.delayMillis = 0;
        simulator.calls.set(0);
        simulator.onRequest = () -> {};
    }

    @AfterEach
    void cleanCatalog() {
        for (long tenant : tenants) {
            jdbc.update("delete from products where company_id = ? and reference = 'XBZ-INTERNAL-TEST'", tenant);
            jdbc.update("delete from categories where company_id = ? and name = 'XBZ internal test'", tenant);

            for (String table : List.of("catalog_company_variants", "catalog_company_products", "catalog_syncs",
                    "xbz_company_variant", "xbz_catalog_sync", "xbz_settings", "xbz_request_reservations")) {
                jdbc.update("delete from " + table + " where company_id = ?", tenant);
            }
            jdbc.update("delete from categories where company_id = ?", tenant);
        }
        jdbc.update("delete from catalog_variants v where v.external_code is not null"
                + " and not exists (select 1 from catalog_company_variants c where c.variant_id = v.id)");
        jdbc.update("delete from catalog_products p where p.source = 'XBZ'"
                + " and not exists (select 1 from catalog_variants v where v.product_id = p.id)");
    }

    public record Tenant(AuthResponse user, long company, long supplier) {
        public String path() { return PATH + "/" + supplier + "/xbz"; }
    }

    public Tenant tenant() {
        var tenant = unconfiguredTenant();
        assertThat(call(tenant.user(), HttpMethod.PUT, tenant.path(), new UpdateSettings("99000000000999", "catalog-fictional-secret"), String.class)
                .getStatusCode().value()).isEqualTo(200);
        return tenant;
    }

    protected void trackCatalogCompany(long company) {
        tenants.add(company);
    }

    protected Tenant unconfiguredTenant() {
        var user = register();
        long company = company(user);
        trackCatalogCompany(company);
        long supplier = seed(company, "XBZ", "XBZ", true);
        return new Tenant(user, company, supplier);
    }

    protected ResponseEntity<String> sync(Tenant tenant) {
        return call(tenant.user(), HttpMethod.POST, tenant.path() + "/catalog/sync", null, String.class);
    }

    protected ResponseEntity<String> query(Tenant tenant, String query) {
        return call(tenant.user(), HttpMethod.GET, CATALOG + query, null, String.class);
    }

    public static String volume(int count) {
        return IntStream.range(0, count).mapToObj(i ->
                "{\"CodigoXbz\":\"VOL-" + i + "\",\"CodigoAmigavel\":\"GRP-" + (i / 3)
                        + "\",\"Nome\":\"Produto de volume\",\"PrecoVenda\":17.52,\"QuantidadeDisponivel\":17,\"Descricao\":\""
                        + "D".repeat(1050) + "\"}").collect(Collectors.joining(",", "[", "]"));
    }

    @TestConfiguration
    public static class Configuration {
        @Bean(destroyMethod = "close")
        Simulator catalogSimulator() throws Exception { return new Simulator(); }

        @Bean
        @Primary
        XbzClient catalogSimulatorClient(Simulator simulator,
                                         @org.springframework.beans.factory.annotation.Value("${app.xbz.catalog.timeout-seconds}") int timeout) {
            return new XbzClient(HttpClient.newBuilder().sslContext(simulator.tls)
                    .connectTimeout(Duration.ofSeconds(2)).build(), simulator.endpoint(),
                    Duration.ofSeconds(timeout));
        }
    }

    public static class Simulator implements AutoCloseable {
        final javax.net.ssl.SSLContext tls;
        final HttpsServer server;
        final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        public final AtomicInteger calls = new AtomicInteger();
        public volatile String body;
        public volatile int status;
        public volatile long delayMillis;
        public volatile Runnable onRequest = () -> {};

        Simulator() throws Exception {
            tls = XbzConnectionIntegrationTest.Simulator.createTls();
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            server.setExecutor(executor);
            server.createContext("/catalog", exchange -> {
                try (exchange) {
                    onRequest.run();
                    calls.incrementAndGet();
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, bytes.length);
                    int prefix = 0;
                    if (delayMillis > 0) {
                        prefix = Math.min(64, bytes.length);
                        exchange.getResponseBody().write(bytes, 0, prefix);
                        exchange.getResponseBody().flush();
                        java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(delayMillis).toNanos());
                    }
                    exchange.getResponseBody().write(bytes, prefix, bytes.length - prefix);
                }
            });
            server.start();
        }

        URI endpoint() { return URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/catalog"); }

        @Override
        public void close() { server.stop(0); executor.shutdownNow(); }
    }
}
