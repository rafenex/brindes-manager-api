package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@Profile("!local")
@ConditionalOnProperty(name = "app.xbz.catalog.auto-sync-enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class XbzCatalogScheduler {

    private final XbzCatalogSyncRepository repository;
    private final XbzCatalogSyncService catalog;

    @Scheduled(cron = "0 0 0,6,12,18 * * *", zone = "America/Sao_Paulo")
    public void syncConfiguredCompanies() {
        for (var target : repository.configuredTargets()) {
            long company = target.companyId();
            long supplier = target.supplierId();
            try {
                var result = catalog.sync(company, supplier);
                if (result.lastSync() == null) {
                    log.info("XBZ scheduled sync outcome=quota_exhausted company_id={} supplier_id={}", company, supplier);
                } else {
                    log.info("XBZ scheduled sync outcome=success company_id={} supplier_id={} products={}",
                            company, supplier, result.lastSync().productCount());
                }
            } catch (ResponseStatusException exception) {
                log.warn("XBZ scheduled sync outcome=failure company_id={} supplier_id={} status={}",
                        company, supplier, exception.getStatusCode().value());
            } catch (RuntimeException exception) {
                log.error("XBZ scheduled sync outcome=failure company_id={} supplier_id={} exception_type={}",
                        company, supplier, exception.getClass().getSimpleName());
            }
        }
    }
}
