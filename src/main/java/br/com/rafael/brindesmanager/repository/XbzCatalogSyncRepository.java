package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.XbzCatalogReader.Catalog;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class XbzCatalogSyncRepository {
    private static final int PUBLICATION_TIMEOUT_SECONDS = 120;
    private static final int LEASE_MARGIN_SECONDS = 30;

    public record Summary(Instant completedAt, int productCount, long unconfirmedVariantCount) {}

    private final JdbcTemplate jdbc;
    private final XbzCatalogWriteRepository catalog;

    @Value("${app.xbz.catalog.timeout-seconds}")
    private int catalogTimeoutSeconds;

    public boolean acquire(long company, UUID attempt) {
        long leaseSeconds = (long) catalogTimeoutSeconds + PUBLICATION_TIMEOUT_SECONDS + LEASE_MARGIN_SECONDS;
        return jdbc.update("""
                insert into xbz_catalog_sync (company_id, attempt_id, attempt_expires_at)
                values (?, ?, clock_timestamp() + ? * interval '1 second')
                on conflict (company_id) do update set attempt_id = excluded.attempt_id,
                    attempt_expires_at = clock_timestamp() + ? * interval '1 second'
                where xbz_catalog_sync.attempt_id is null or xbz_catalog_sync.attempt_expires_at <= clock_timestamp()
                """, company, attempt, leaseSeconds, leaseSeconds) == 1;
    }

    public void release(long company, UUID attempt) {
        jdbc.update("""
                update xbz_catalog_sync set attempt_id = null, attempt_expires_at = null
                where company_id = ? and attempt_id = ?
                """, company, attempt);
    }

    @Transactional(timeout = PUBLICATION_TIMEOUT_SECONDS)
    public Summary publish(long company, UUID attempt, Catalog data) {
        var owned = jdbc.queryForList("""
                select company_id from xbz_catalog_sync where company_id = ? and attempt_id = ?
                and attempt_expires_at > clock_timestamp() for update
                """, Long.class, company, attempt);
        if (owned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de sincronização XBZ expirou");
        }
        int count = catalog.upsert(company, data);
        catalog.reconcile(company, data);
        int updated = jdbc.update("""
                update xbz_catalog_sync set last_success_at = clock_timestamp(), last_product_count = ?
                where company_id = ? and attempt_id = ? and attempt_expires_at > clock_timestamp()
                """, count, company, attempt);
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de sincronização XBZ expirou");
        }
        return summary(company);
    }

    public Summary summary(long company) {
        return jdbc.query("""
                select last_success_at, last_product_count,
                    (select count(*) from xbz_company_variant c
                     where c.company_id = s.company_id and c.confirmation_status = 'UNCONFIRMED') as unconfirmed_count
                from xbz_catalog_sync s where s.company_id = ? and s.last_success_at is not null
                """, (rs, row) -> new Summary(rs.getObject("last_success_at", OffsetDateTime.class).toInstant(),
                rs.getInt("last_product_count"), rs.getLong("unconfirmed_count")), company).stream().findFirst().orElse(null);
    }
}
