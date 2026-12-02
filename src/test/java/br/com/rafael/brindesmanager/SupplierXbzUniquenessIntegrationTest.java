package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierXbzUniquenessIntegrationTest extends SupplierIntegrationSupport {

    @Autowired TransactionTemplate transactions;

    @Test
    void databaseEnforcesUniquenessAcrossIndependentTransactions() throws Exception {
        long company = company(register());
        long other = company(register());
        seed(company, "Inativo 1", "XBZ", false);
        seed(company, "Inativo 2", "XBZ", false);
        seed(company, "Manual 1", "MANUAL", true);
        seed(company, "Manual 2", "MANUAL", true);
        seed(other, "Outra empresa", "XBZ", true);

        var ready = new CyclicBarrier(2);
        Callable<Boolean> insert = () -> {
            try {
                return transactions.execute(status -> {
                    jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                    try {
                        ready.await(5, TimeUnit.SECONDS);
                    } catch (Exception exception) {
                        throw new IllegalStateException("Transações concorrentes não chegaram à barreira", exception);
                    }
                    seed(company, "Disputa", "XBZ", true);
                    return true;
                });
            } catch (DuplicateKeyException expected) {
                assertThat(expected.getMostSpecificCause().getMessage()).contains("uk_suppliers_company_active_xbz");
                return false;
            }
        };

        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(insert);
            var second = workers.submit(insert);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("""
                select count(*) from suppliers where company_id = ? and active and integration_type = 'XBZ'
                """, Long.class, company)).isEqualTo(1L);
    }
}
