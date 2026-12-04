package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.XbzCatalogReader.Catalog;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class XbzCatalogSyncRepository {
    private static final int PUBLICATION_TIMEOUT_SECONDS = 120;
    private static final int LEASE_MARGIN_SECONDS = 30;

    public record Target(long companyId, long supplierId) {}

    public record Summary(Instant completedAt, int productCount, long unconfirmedVariantCount,
                          long catalogProductCount, long notReceivedProductCount) {}

    static final String SUMMARY_SQL = """
            select s.last_success_at, s.last_product_count, counts.*
            from catalog_syncs s
            cross join lateral (
                select count(*) filter (where visible) as catalog_product_count,
                       count(*) filter (where visible and not received) as not_received_product_count,
                       coalesce(sum(unconfirmed), 0) as unconfirmed_count
                from (
                    select bool_or(not cv.hidden) as visible,
                           bool_or(cv.confirmation_status = 'PRESENT') as received,
                           count(*) filter (where cv.confirmation_status = 'UNCONFIRMED') as unconfirmed
                    from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    join catalog_products p on p.id = v.product_id
                    where cv.company_id = s.company_id and v.active and p.source = 'XBZ'
                    group by v.product_id
                ) products
            ) counts
            where s.company_id = ? and s.last_success_at is not null
            """;

    private final JdbcTemplate jdbc;
    private final XbzCatalogWriteRepository catalog;

    @Value("${app.xbz.catalog.timeout-seconds}")
    private int catalogTimeoutSeconds;

    public List<Target> configuredTargets() {
        return jdbc.query("""
                select s.company_id, s.id
                from suppliers s
                where s.active and s.integration_type = 'XBZ'
                    and exists (
                        select 1 from xbz_settings x where x.supplier_id = s.id and x.company_id = s.company_id
                    )
                order by s.company_id
                """, (row, index) -> new Target(row.getLong("company_id"), row.getLong("id")));
    }

    public boolean acquire(long company, UUID attempt) {
        long leaseSeconds = (long) catalogTimeoutSeconds + PUBLICATION_TIMEOUT_SECONDS + LEASE_MARGIN_SECONDS;
        return jdbc.update("""
                insert into catalog_syncs (company_id, attempt_id, attempt_expires_at)
                values (?, ?, clock_timestamp() + ? * interval '1 second')
                on conflict (company_id) do update set attempt_id = excluded.attempt_id,
                    attempt_expires_at = clock_timestamp() + ? * interval '1 second'
                where catalog_syncs.attempt_id is null or catalog_syncs.attempt_expires_at <= clock_timestamp()
                """, company, attempt, leaseSeconds, leaseSeconds) == 1;
    }

    public void release(long company, UUID attempt) {
        jdbc.update("""
                update catalog_syncs set attempt_id = null, attempt_expires_at = null
                where company_id = ? and attempt_id = ?
                """, company, attempt);
    }

    @Transactional(timeout = PUBLICATION_TIMEOUT_SECONDS)
    public Summary publish(long company, long supplier, UUID attempt, Catalog data) {
        var owned = jdbc.queryForList("""
                select company_id from catalog_syncs where company_id = ? and attempt_id = ?
                and attempt_expires_at > clock_timestamp() for update
                """, Long.class, company, attempt);
        if (owned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de sincronização XBZ expirou");
        }
        int count = catalog.upsert(company, data);
        catalog.reconcile(company, data);
        int updated = jdbc.update("""
                update catalog_syncs set last_success_at = clock_timestamp(), last_product_count = ?,
                    supplier_id = ?
                where company_id = ? and attempt_id = ? and attempt_expires_at > clock_timestamp()
                """, count, supplier, company, attempt);
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de sincronização XBZ expirou");
        }
        return summary(company);
    }

    public void refreshCatalogStatistics() {
        jdbc.execute("analyze catalog_products, catalog_company_products, catalog_variants, catalog_company_variants");
    }

    public record Operation(String outcome, OffsetDateTime at) {}

    public void recordOutcome(long company, UUID attempt, String outcome) {
        jdbc.update("""
                update catalog_syncs set last_outcome = ?, last_operation_at = clock_timestamp()
                where company_id = ? and attempt_id = ?
                """, outcome, company, attempt);
    }

    public Operation lastOperation(long company) {
        return jdbc.query("""
                select last_outcome, last_operation_at from catalog_syncs
                where company_id = ? and last_outcome is not null
                """, (row, index) -> new Operation(row.getString(1), row.getObject(2, OffsetDateTime.class)), company)
                .stream().findFirst().orElse(null);
    }

    public Summary summary(long company) {
        return jdbc.query(SUMMARY_SQL, (rs, row) -> readSummary(rs), company).stream().findFirst().orElse(null);
    }

    static Summary readSummary(ResultSet row) throws SQLException {
        OffsetDateTime completedAt = row.getObject("last_success_at", OffsetDateTime.class);
        return completedAt == null ? null : new Summary(completedAt.toInstant(), row.getInt("last_product_count"),
                row.getLong("unconfirmed_count"), row.getLong("catalog_product_count"),
                row.getLong("not_received_product_count"));
    }
}
