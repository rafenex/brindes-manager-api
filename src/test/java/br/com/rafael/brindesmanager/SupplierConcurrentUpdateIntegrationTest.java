package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.request.SupplierRequest;
import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.security.CustomUserDetails;
import br.com.rafael.brindesmanager.service.SupplierService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierConcurrentUpdateIntegrationTest extends SupplierIntegrationSupport {

    @Autowired TransactionTemplate transactions;
    @Autowired SupplierService service;
    @Autowired AppUserRepository users;

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void concurrentChangesPreserveBothWrites(boolean editFirst, boolean targetActive) throws Exception {
        var owner = register();
        long id = seed(company(owner), "Original", "MANUAL", !targetActive);
        String path = PATH + "/" + id;
        var original = call(owner, HttpMethod.GET, path, null, SupplierResponse.class).getBody();
        var principal = new CustomUserDetails(users.findByIdAndActiveTrue(owner.userId()).orElseThrow());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        try (var executor = Executors.newSingleThreadExecutor()) {
            var second = transactions.execute(status -> {
                jdbc.execute("set local idle_in_transaction_session_timeout = '15s'");
                if (editFirst) {
                    service.update(id, new SupplierRequest("Editado", null, null, null, null, "Dados novos", "MANUAL"));
                } else {
                    service.updateStatus(id, targetActive);
                }
                var pending = executor.submit(() -> editFirst
                        ? call(owner, HttpMethod.PATCH, path + "/status", Map.of("active", targetActive), SupplierResponse.class)
                        : call(owner, HttpMethod.PUT, path, Map.of("name", "Editado", "integrationType", "MANUAL",
                                "notes", "Dados novos"), SupplierResponse.class));
                int lockingPid = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                awaitBlockedTransaction(lockingPid);
                return pending;
            });
            assertThat(second.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            SecurityContextHolder.clearContext();
        }

        var result = call(owner, HttpMethod.GET, path, null, SupplierResponse.class).getBody();
        assertThat(result.id()).isEqualTo(id);
        assertThat(result.name()).isEqualTo("Editado");
        assertThat(result.notes()).isEqualTo("Dados novos");
        assertThat(result.active()).isEqualTo(targetActive);
        assertThat(result.createdAt()).isEqualTo(original.createdAt());
        assertThat(result.updatedAt()).isAfter(original.createdAt());
    }

    private void awaitBlockedTransaction(int lockingPid) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            // PostgreSQL caches activity statistics within a transaction.
            jdbc.execute("select pg_stat_clear_snapshot()");
            boolean blocked = Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists (
                        select 1 from pg_stat_activity
                        where ? = any(pg_blocking_pids(pid)) and query ilike '%suppliers%'
                    )
                    """, Boolean.class, lockingPid));
            if (blocked) return;
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        throw new AssertionError("A segunda operação não ficou bloqueada pela primeira transação");
    }
}
