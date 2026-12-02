package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.XbzCatalogScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "APP_XBZ_CATALOG_AUTO_SYNC_ENABLED=true")
class XbzCatalogSchedulerIntegrationTest extends XbzCatalogTestFixtures {

    @Autowired
    private XbzCatalogScheduler scheduler;

    @Autowired
    private ScheduledTaskHolder scheduledTasks;

    @Test
    void schedulesFourRunsInSaoPaulo() throws NoSuchMethodException {
        var schedule = XbzCatalogScheduler.class.getMethod("syncConfiguredCompanies").getAnnotation(Scheduled.class);
        assertThat(schedule.zone()).isEqualTo("America/Sao_Paulo");
        assertThat(scheduledTasks.getScheduledTasks()).anyMatch(task ->
                task.getTask() instanceof CronTask cron && cron.getExpression().equals(schedule.cron()));
        var expression = CronExpression.parse(schedule.cron());
        var midnight = ZonedDateTime.of(2026, 12, 2, 0, 0, 0, 0, ZoneId.of(schedule.zone()));
        var next = midnight.minusSeconds(1);
        for (int hour = 0; hour <= 24; hour += 6) {
            next = expression.next(next);
            assertThat(next).isEqualTo(midnight.plusHours(hour));
        }
    }

    @Test
    void updatesTheCatalogAndReusesExistingPricing(CapturedOutput output) {
        var eligible = tenant();
        var inactive = tenant();
        jdbc.update("update suppliers set active = false where id = ?", inactive.supplier());
        seed(company(register()), "Sem configuração", "XBZ", true);

        assertThat(sync(eligible).getStatusCode()).isEqualTo(HttpStatus.OK);
        jdbc.update("""
                update catalog_company_products cp set margin_percent = 20
                from catalog_products p where cp.product_id = p.id
                and cp.company_id = ? and p.reference = 'CANECA'
                """, eligible.company());
        simulator.body = """
                [{"CodigoXbz":"001","CodigoAmigavel":"CANECA","Nome":"Caneca atualizada",
                  "PrecoVenda":80,"QuantidadeDisponivel":7},
                 {"CodigoXbz":"018-NOVA","CodigoAmigavel":"CANECA","PrecoVenda":40},
                 {"CodigoXbz":"018-PRODUTO","CodigoAmigavel":"NOVO","PrecoVenda":100}]
                """;

        scheduler.syncConfiguredCompanies();

        assertThat(simulator.calls.get()).isEqualTo(2);
        assertThat(query(eligible, "?q=Caneca atualizada").getBody()).contains("Caneca atualizada");
        assertThat(commercial(eligible, "001", "source_price")).isEqualByComparingTo("80");
        assertThat(commercial(eligible, "001", "source_stock")).isEqualByComparingTo("7");
        assertThat(commercial(eligible, "001", "sale_price")).isEqualByComparingTo("100");
        assertThat(commercial(eligible, "018-NOVA", "sale_price")).isEqualByComparingTo("100");
        assertThat(commercial(eligible, "018-PRODUTO", "sale_price")).isNull();
        assertThat(jdbc.queryForObject("""
                select cp.margin_percent from catalog_company_products cp join catalog_products p on p.id = cp.product_id
                where cp.company_id = ? and p.reference = 'CANECA'
                """, BigDecimal.class, eligible.company())).isEqualByComparingTo("20");
        assertThat(output.getAll()).contains("outcome=success company_id=" + eligible.company());
    }

    @Test
    void continuesAfterFailureAndSkipsAnExhaustedCompany(CapturedOutput output) {
        var failure = tenant();
        var exhausted = tenant();
        var healthy = tenant();
        assertThat(sync(failure).getStatusCode()).isEqualTo(HttpStatus.OK);
        var previous = jdbc.queryForMap("select last_success_at from catalog_syncs where company_id = ?", failure.company());
        jdbc.update("""
                insert into xbz_request_reservations (company_id, reserved_at)
                select ?, clock_timestamp() - interval '1 hour' from generate_series(1, 24)
                """, exhausted.company());
        simulator.onRequest = () -> simulator.status = simulator.calls.get() == 1 ? 503 : 200;

        scheduler.syncConfiguredCompanies();

        assertThat(simulator.calls.get()).isEqualTo(3);
        assertThat(jdbc.queryForMap("select last_success_at from catalog_syncs where company_id = ?", failure.company()))
                .isEqualTo(previous);
        assertThat(query(healthy, "").getBody()).contains("CANECA");
        assertThat(output.getAll()).contains(
                "outcome=failure company_id=" + failure.company(),
                "outcome=quota_exhausted company_id=" + exhausted.company(),
                "outcome=success company_id=" + healthy.company());
    }

    @Test
    void skipsACompanyWithAManualSyncInProgress(CapturedOutput output) throws Exception {
        var tenant = tenant();
        var inProgress = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        simulator.onRequest = () -> {
            inProgress.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        };
        var manual = CompletableFuture.supplyAsync(() -> sync(tenant));
        try {
            assertThat(inProgress.await(3, TimeUnit.SECONDS)).isTrue();
            scheduler.syncConfiguredCompanies();
            assertThat(output.getAll()).contains("outcome=failure company_id=" + tenant.company())
                    .contains("status=409");
        } finally {
            release.countDown();
            assertThat(manual.get(6, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(simulator.calls.get()).isEqualTo(1);
    }

    private BigDecimal commercial(Tenant tenant, String code, String column) {
        return jdbc.queryForObject("""
                select %s from catalog_company_variants cv join catalog_variants v on v.id = cv.variant_id
                join catalog_company_products cp on cp.product_id = v.product_id and cp.company_id = cv.company_id
                where cv.company_id = ? and v.external_code = ?
                """.formatted(("sale_price".equals(column) ? "cp." : "cv.") + column), BigDecimal.class, tenant.company(), code);
    }
}
