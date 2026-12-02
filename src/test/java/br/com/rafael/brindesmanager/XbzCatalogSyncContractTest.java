package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogSyncContractTest extends XbzCatalogTestFixtures {
    @Test
    void protectsSyncAndSharesCompanyQuota() {
        var tenant = tenant();
        var other = tenant();
        String path = tenant.path() + "/catalog/sync";
        assertThat(call(null, HttpMethod.POST, path, null, String.class).getStatusCode().value()).isEqualTo(401);
        assertThat(call(other.user(), HttpMethod.POST, path, null, String.class).getStatusCode().value()).isEqualTo(404);
        assertThat(call(asRegularUser(other.user()), HttpMethod.POST, path, null, String.class)
                .getStatusCode().value()).isEqualTo(403);
        assertThat(simulator.calls.get()).isZero();
        jdbc.update("update suppliers set active = false where id = ?", tenant.supplier());
        assertThat(sync(tenant).getStatusCode().value()).isEqualTo(409);
        jdbc.update("update suppliers set active = true where id = ?", tenant.supplier());
        var success = sync(tenant);
        assertThat(success.getStatusCode().value()).isEqualTo(200);
        assertThat(success.getBody()).contains("completedAt", "\"productCount\":2", "\"remaining\":23");
        jdbc.update("""
                insert into xbz_request_reservations (company_id, reserved_at)
                select ?, ? from generate_series(1, 23)
                """, tenant.company(), java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1));
        var exhausted = sync(tenant);
        assertThat(exhausted.getStatusCode().value()).isEqualTo(429);
        assertThat(exhausted.getBody()).contains("\"remaining\":0");
        assertThat(simulator.calls.get()).isEqualTo(1);
    }
}
