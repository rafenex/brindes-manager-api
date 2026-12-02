package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.XbzQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

class XbzQuotaIntegrationTest extends SupplierIntegrationSupport {

    @Autowired XbzQuotaService quota;
    @MockitoBean(name = "xbzClock") Clock clock;
    private long company;

    @AfterEach
    void removeReservations() {
        if (company != 0) jdbc.update("delete from xbz_request_reservations where company_id = ?", company);
    }

    @Test
    void serializesTwoCallersAndExpiresOnlyTheOldestReservation() throws Exception {
        company = company(register());
        long other = company(register());
        Instant now = Instant.parse("2026-12-01T20:00:00Z");
        when(clock.instant()).thenReturn(now);
        insert(now.minusSeconds(86399));
        for (int i = 0; i < 22; i++) insert(now.minusSeconds(1));
        assertThat(quota.read(company).remaining()).isEqualTo(1);
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return quota.reserve(company, () -> "teste");
            });
            var second = workers.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return quota.reserve(company, () -> "outro chamador");
            });
            var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results.stream().filter(result -> result.preparedRequest() != null)).hasSize(1);
        }
        assertThat(quota.read(company)).isEqualTo(new XbzQuotaService.Quota(24, 0, 24));
        assertThat(quota.read(other)).isEqualTo(new XbzQuotaService.Quota(0, 24, 24));
        when(clock.instant()).thenReturn(now.plusSeconds(1));
        assertThat(quota.read(company)).isEqualTo(new XbzQuotaService.Quota(23, 1, 24));
    }

    private void insert(Instant time) {
        jdbc.update("insert into xbz_request_reservations(company_id, reserved_at) values (?, ?)",
                company, OffsetDateTime.ofInstant(time, ZoneOffset.UTC));
    }
}
