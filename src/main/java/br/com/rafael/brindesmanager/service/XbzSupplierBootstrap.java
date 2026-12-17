package br.com.rafael.brindesmanager.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Ensures an active XBZ supplier exists for each active company that has complete XBZ credentials
 * configured via backend environment variables, reusing any existing supplier without duplication.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class XbzSupplierBootstrap {

    private final CompanyIntegrationEnvResolver envResolver;
    private final XbzSettingsService xbzSettingsService;

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        provisionConfiguredCompanies();
    }

    public int provisionConfiguredCompanies() {
        int provisioned = 0;
        for (var company : envResolver.findActiveCompaniesWithCode()) {
            var xbz = envResolver.resolveXbz(company.companyId());
            if (xbz.complete()) {
                long supplierId = xbzSettingsService.ensureXbzSupplier(company.companyId());
                provisioned++;
                log.info("XBZ supplier ensured for company_id={} code={} supplier_id={}",
                        company.companyId(), company.code(), supplierId);
            } else if (xbz.isIncomplete()) {
                log.warn("XBZ env configuration incomplete for company_id={} code={}: {}",
                        company.companyId(), company.code(), xbz.errorMessage());
            }
        }
        return provisioned;
    }
}
