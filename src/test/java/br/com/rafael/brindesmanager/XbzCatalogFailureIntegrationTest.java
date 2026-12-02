package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class XbzCatalogFailureIntegrationTest extends XbzCatalogTestFixtures {
    @Test
    void preservesPublishedDataForInvalidBodiesProviderErrorTimeoutAndFailedBatch(CapturedOutput output) {
        var tenant = tenant();
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(200);
        var before = snapshot(tenant);
        for (String body : List.of("[]", "[{\"CodigoXbz\":\"001\"}]", "[", "[{\"CodigoXbz\":\"001\",\"CodigoAmigavel\":\"A\",\"QuantidadeDisponivel\":1.5}]",
                "[{\"CodigoXbz\":\"001\",\"CodigoAmigavel\":\"A\"},{\"CodigoXbz\":\"001\",\"CodigoAmigavel\":\"B\"}]", "{\"partial\":true}")) {
            simulator.body = body;
            assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
            assertThat(snapshot(tenant)).isEqualTo(before);
        }
        simulator.status = 500;
        assertThat(sync(tenant).getBody()).contains("A XBZ retornou um erro");
        simulator.status = 200;
        simulator.body = volume(700);
        simulator.delayMillis = 4500;
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
        simulator.delayMillis = 0;
        assertThat(snapshot(tenant)).isEqualTo(before);
        assertThat(output.getAll()).containsPattern("operation=catalog stage=catalog_read_and_parse http_status=200 headers_ms=\\d+ catalog_ms=\\d+ elapsed_ms=\\d+ bytes=64 records=1 exception_type=java.util.concurrent.TimeoutException")
                .doesNotContain("catalog-fictional-secret", "99000000000999", "Caneca branca");
        jdbc.execute("alter table catalog_variants add constraint reject_test_variant check (external_code <> 'VOL-699') not valid");
        try {
            assertThat(sync(tenant).getStatusCode().value()).isEqualTo(503);
            assertThat(snapshot(tenant)).isEqualTo(before);
            assertThat(jdbc.queryForObject("""
                    select count(*) from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    where cv.company_id = ? and v.external_code like 'VOL-%'
                    """, Long.class, tenant.company())).isZero();
            assertThat(jdbc.queryForObject("select count(*) from xbz_request_reservations where company_id = ?",
                    Long.class, tenant.company())).isEqualTo(simulator.calls.get());
        } finally {
            jdbc.execute("alter table catalog_variants drop constraint reject_test_variant");
        }
    }

    @Test
    void logsHeaderTimeStatusCountsAndExceptionTypesWithoutLoggingPayloads(CapturedOutput output) {
        var tenant = tenant();
        simulator.onRequest = () -> assertThat(jdbc.queryForObject("""
                select extract(epoch from attempt_expires_at - clock_timestamp())
                from catalog_syncs where company_id = ?
                """, Double.class, tenant.company())).isBetween(145.0, 154.0);
        int bytes = simulator.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(200);
        simulator.onRequest = () -> {};
        simulator.status = 404;
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
        simulator.status = 200;
        simulator.body = "[{\"CodigoXbz\":\"payload-log-marker\",";
        assertThat(sync(tenant).getBody()).contains("Catálogo XBZ inválido");
        simulator.onRequest = () -> java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(4500));
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(502);
        assertThat(output.getAll())
                .containsPattern("operation=catalog stage=complete http_status=200 headers_ms=\\d+ catalog_ms=\\d+ elapsed_ms=\\d+ bytes=" + bytes + " records=3")
                .containsPattern("stage=http_status http_status=404 headers_ms=\\d+ catalog_ms=null")
                .containsPattern("stage=catalog_read_and_parse http_status=200 .*records=1 exception_type=\\S+InvalidCatalog cause_type=com\\.fasterxml\\.jackson\\.\\S+")
                .containsPattern("stage=awaiting_headers http_status=null headers_ms=null catalog_ms=null .*exception_type=java\\.(util\\.concurrent\\.TimeoutException|net\\.http\\.HttpTimeoutException)")
                .doesNotContain("payload-log-marker", "catalog-fictional-secret", "99000000000999", "/catalog?cnpj=");
    }

    @Test
    void concurrentAndExpiredAttemptsCannotPublishOrReleaseAnotherAttempt() throws Exception {
        var tenant = tenant();
        var other = tenant();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        simulator.onRequest = () -> {
            entered.countDown();
            try {
                if (!release.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("Simulator wait exceeded");
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        };
        var first = CompletableFuture.supplyAsync(() -> sync(tenant));
        try {
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(sync(tenant).getStatusCode().value()).isEqualTo(409);
            assertThat(jdbc.queryForObject("select count(*) from xbz_request_reservations where company_id = ?",
                    Long.class, tenant.company())).isEqualTo(1);
            var nextAttempt = java.util.UUID.randomUUID();
            jdbc.update("update catalog_syncs set attempt_id = ?, attempt_expires_at = now() + interval '1 minute' where company_id = ?",
                    nextAttempt, tenant.company());
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(409);
            assertThat(jdbc.queryForObject("select attempt_id from catalog_syncs where company_id = ?",
                    java.util.UUID.class, tenant.company())).isEqualTo(nextAttempt);
            jdbc.update("update catalog_syncs set attempt_expires_at = clock_timestamp() - interval '1 minute' where company_id = ?",
                    tenant.company());
            var next = CompletableFuture.supplyAsync(() -> sync(tenant));
            var parallel = CompletableFuture.supplyAsync(() -> sync(other));
            assertThat(next.get(6, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(200);
            assertThat(parallel.get(6, TimeUnit.SECONDS).getStatusCode().value()).isEqualTo(200);
        } finally {
            release.countDown();
        }
    }

    private List<Object> snapshot(Tenant tenant) {
        return List.of(jdbc.queryForList("""
                        select v.external_code, v.name, v.description, v.primary_color, v.secondary_color,
                               v.source_category, v.source_subcategory, v.image_url, v.height, v.width, v.depth,
                               cv.source_price, cv.source_stock, cv.stock_reported_in_latest, cv.confirmation_status
                        from catalog_company_variants cv
                        join catalog_variants v on v.id = cv.variant_id
                        where cv.company_id = ? order by v.external_code
                        """, tenant.company()),
                jdbc.queryForList("""
                        select last_success_at, last_product_count, supplier_id from catalog_syncs where company_id = ?
                        """, tenant.company()));
    }
}
