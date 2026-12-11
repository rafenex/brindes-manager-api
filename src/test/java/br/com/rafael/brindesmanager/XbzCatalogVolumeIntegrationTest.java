package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.repository.CatalogQueryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class XbzCatalogVolumeIntegrationTest extends XbzCatalogTestFixtures {
    @MockitoSpyBean CatalogQueryRepository readRepository;

    @Test
    void importsRealisticAndLargerCatalogsWithBoundedReads() throws Exception {
        for (int count : new int[]{11971, 20000}) {
            var tenant = tenant();
            simulator.body = volume(count);
            int bytes = simulator.body.getBytes(StandardCharsets.UTF_8).length;
            int before = simulator.calls.get();
            var memory = ManagementFactory.getMemoryMXBean();
            long initial = memory.getHeapMemoryUsage().getUsed();
            var peak = new AtomicLong(initial);
            var running = new AtomicBoolean(true);
            Thread watcher = Thread.startVirtualThread(() -> {
                while (running.get()) {
                    peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                }
            });
            long started = System.nanoTime();
            try {
                var result = sync(tenant);
                assertThat(result.getStatusCode().value()).as(result.getBody()).isEqualTo(200);
            } finally {
                running.set(false);
                watcher.join();
            }
            long elapsed = (System.nanoTime() - started) / 1_000_000;
            assertThat(simulator.calls.get()).isEqualTo(before + 1);
            assertThat(jdbc.queryForObject("select count(*) from catalog_company_variants where company_id = ?", Long.class,
                    tenant.company())).isEqualTo(count);
            int groups = (count + 2) / 3;
            clearInvocations(readRepository);
            long queryStarted = System.nanoTime();
            assertThat(query(tenant, "?size=20").getBody()).contains("\"totalItems\":" + groups);
            long pageMillis = (System.nanoTime() - queryStarted) / 1_000_000;
            queryStarted = System.nanoTime();
            var found = query(tenant, "?q=VOL-1&size=20");
            long searchMillis = (System.nanoTime() - queryStarted) / 1_000_000;
            assertThat(found.getStatusCode().is2xxSuccessful()).isTrue();
            assertThat(found.getBody()).contains("\"totalItems\":1", "\"externalCode\":\"VOL-1\"");
            verify(readRepository).groups(tenant.company(), "", "XBZ", 20, 0);
            verify(readRepository).groups(tenant.company(), "VOL-1", "XBZ", 20, 0);
            verify(readRepository).variants(eq(tenant.company()), argThat(list -> list.size() == 20));
            verify(readRepository).variants(eq(tenant.company()), argThat(list -> list.size() == 1));
            assertThat(pageMillis).as("page response in ms").isLessThan(1000);
            assertThat(searchMillis).as("search response in ms").isLessThan(1000);
            System.out.printf("CATALOG_READ records=%d page_ms=%d search_ms=%d%n", count, pageMillis, searchMillis);
            System.out.printf("XBZ_VOLUME records=%d groups=%d bytes=%d elapsed_ms=%d heap_peak_mib=%.1f heap_delta_mib=%.1f batch_capacity=500%n",
                    count, groups, bytes, elapsed, peak.get() / 1048576.0, (peak.get() - initial) / 1048576.0);
        }
    }

    @Test
    void refusesRecordAndByteOverflowWithoutChangingThePublishedSummary() {
        var tenant = tenant();
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(200);
        String before = query(tenant, "").getBody();
        simulator.body = "[" + "{\"CodigoXbz\":\"0\",\"CodigoAmigavel\":\"A\"},".repeat(25000)
                + "{\"CodigoXbz\":\"0\",\"CodigoAmigavel\":\"A\"}]";
        assertThat(sync(tenant).getBody()).contains("Catálogo XBZ inválido");
        assertThat(query(tenant, "").getBody()).isEqualTo(before);
        simulator.body = " ".repeat(33554432) + volume(1);
        assertThat(sync(tenant).getBody()).contains("Catálogo XBZ inválido");
        assertThat(query(tenant, "").getBody()).isEqualTo(before);
    }
}
