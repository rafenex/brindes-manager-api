package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.CompanyIntegrationEnvResolver;
import br.com.rafael.brindesmanager.service.NotificationService;
import br.com.rafael.brindesmanager.service.NotificationService.RemovedCatalogSummary;
import br.com.rafael.brindesmanager.service.NotificationService.StockTransition;
import br.com.rafael.brindesmanager.service.XbzCatalogReader.Catalog;
import br.com.rafael.brindesmanager.service.XbzCatalogReader.Variant;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class XbzCatalogSyncRepository {
    private static final int PUBLICATION_TIMEOUT_SECONDS = 120;
    private static final int LEASE_MARGIN_SECONDS = 30;

    public record Target(long companyId, long supplierId) {}

    public record Summary(Instant completedAt, int productCount, long unconfirmedVariantCount,
                          long catalogProductCount, long notReceivedProductCount) {}

    public record PublishOutcome(Summary summary, List<StockTransition> stockTransitions,
                                 RemovedCatalogSummary removedCatalog) {}

    private record PublishedVariantSnapshot(long productId, String productName, String reference, Long sourceStock) {}

    private record RemovedProductRow(long productId, String label, boolean published) {}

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
    private final CompanyIntegrationEnvResolver envResolver;
    private final XbzCatalogWriteRepository catalog;

    @Value("${app.xbz.catalog.timeout-seconds}")
    private int catalogTimeoutSeconds;

    public List<Target> configuredTargets() {
        List<Target> candidates = jdbc.query("""
                select s.company_id, s.id,
                       exists (
                           select 1 from xbz_settings x where x.supplier_id = s.id and x.company_id = s.company_id
                       ) as has_db_settings
                from suppliers s
                join companies c on c.id = s.company_id and c.active = true
                where s.active and s.integration_type = 'XBZ'
                order by s.company_id
                """, (row, index) -> {
            long companyId = row.getLong("company_id");
            long supplierId = row.getLong("id");
            boolean hasDb = row.getBoolean("has_db_settings");
            var env = envResolver.resolveXbz(companyId);
            if (env.managedByServer()) {
                return env.complete() ? new Target(companyId, supplierId) : null;
            }
            return hasDb ? new Target(companyId, supplierId) : null;
        });
        return candidates.stream().filter(java.util.Objects::nonNull).toList();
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
        return publishWithChanges(company, supplier, attempt, data).summary();
    }

    @Transactional(timeout = PUBLICATION_TIMEOUT_SECONDS)
    public PublishOutcome publishWithChanges(long company, long supplier, UUID attempt, Catalog data) {
        var owned = jdbc.queryForList("""
                select company_id from catalog_syncs where company_id = ? and attempt_id = ?
                and attempt_expires_at > clock_timestamp() for update
                """, Long.class, company, attempt);
        if (owned.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de sincronização XBZ expirou");
        }
        List<StockTransition> stockTransitions = detectPublishedStockTransitions(company, data);
        RemovedCatalogSummary removedCatalog = detectNewlyRemovedProducts(company, data);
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
        return new PublishOutcome(summary(company), stockTransitions, removedCatalog);
    }

    private List<StockTransition> detectPublishedStockTransitions(long company, Catalog data) {
        if (data == null || data.variants() == null || data.variants().isEmpty()) {
            return List.of();
        }
        Map<String, PublishedVariantSnapshot> previousByCode = new HashMap<>();
        jdbc.query("""
                select v.external_code, p.id as product_id,
                       coalesce(cp.display_name, p.name) as product_name,
                       coalesce(cp.display_reference, p.reference) as product_reference,
                       cv.source_stock
                from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.company_id = cv.company_id and cp.product_id = p.id
                join loja_publications lp on lp.company_id = cv.company_id and lp.product_id = p.id
                where cv.company_id = ? and p.source = 'XBZ' and v.active and not cv.hidden
                  and v.external_code is not null and lp.status = 'PUBLISHED'
                """, rs -> {
            Long stock = rs.getObject("source_stock") == null ? null : rs.getLong("source_stock");
            previousByCode.put(rs.getString("external_code"), new PublishedVariantSnapshot(
                    rs.getLong("product_id"),
                    rs.getString("product_name"),
                    rs.getString("product_reference"),
                    stock
            ));
        }, company);

        if (previousByCode.isEmpty()) {
            return List.of();
        }

        List<StockTransition> transitions = new ArrayList<>();
        for (Variant incoming : data.variants()) {
            PublishedVariantSnapshot previous = previousByCode.get(incoming.code());
            if (previous == null) {
                continue;
            }
            var type = NotificationService.evaluateStockTransition(previous.sourceStock(), incoming.stock());
            if (type != null) {
                transitions.add(new StockTransition(
                        previous.productId(),
                        previous.productName(),
                        previous.reference(),
                        Math.max(previous.sourceStock(), 0L),
                        Math.max(incoming.stock(), 0L),
                        type
                ));
            }
        }
        return transitions;
    }

    private RemovedCatalogSummary detectNewlyRemovedProducts(long company, Catalog data) {
        String[] incomingCodes = (data == null || data.variants() == null)
                ? new String[0]
                : data.variants().stream().map(Variant::code).toArray(String[]::new);
        List<RemovedProductRow> rows = jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select p.id as product_id,
                           coalesce(cp.display_reference, p.reference, cp.display_name, p.name) as label,
                           coalesce(lp.status = 'PUBLISHED', false) as published
                    from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    join catalog_products p on p.id = v.product_id
                    join catalog_company_products cp on cp.company_id = cv.company_id and cp.product_id = p.id
                    left join loja_publications lp on lp.company_id = cv.company_id and lp.product_id = p.id
                    where cv.company_id = ? and p.source = 'XBZ' and v.active and not cv.hidden
                    group by p.id, cp.display_reference, p.reference, cp.display_name, p.name, lp.status
                    having bool_or(cv.confirmation_status = 'PRESENT')
                       and not bool_or(v.external_code = any (?))
                    order by coalesce(lp.status = 'PUBLISHED', false) desc, p.id asc
                    """);
            statement.setLong(1, company);
            statement.setArray(2, connection.createArrayOf("text", incomingCodes));
            return statement;
        }, (rs, rowNum) -> new RemovedProductRow(
                rs.getLong("product_id"),
                rs.getString("label"),
                rs.getBoolean("published")
        ));
        if (rows.isEmpty()) {
            return new RemovedCatalogSummary(0, 0, List.of());
        }
        int publishedCount = (int) rows.stream().filter(RemovedProductRow::published).count();
        List<String> samples = rows.stream()
                .map(RemovedProductRow::label)
                .filter(label -> label != null && !label.isBlank())
                .limit(5)
                .toList();
        return new RemovedCatalogSummary(rows.size(), publishedCount, samples);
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
