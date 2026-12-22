package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.service.XbzSupplierBootstrap;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "XBZ_CNPJ_DVR=11111111000111",
        "XBZ_API_KEY_DVR=secret-xbz-dvr-042",
        "XBZ_CNPJ_EMP2=22222222000122",
        "XBZ_API_KEY_EMP2=secret-xbz-emp2-042",
        "XBZ_API_KEY_INC=secret-xbz-inc-only-key"
})
class EnvIntegrationsAndOwnSiteIntegrationTest extends XbzCatalogTestFixtures {

    private static final String XBZ = "/api/integrations/xbz";

    @Autowired
    private XbzSupplierBootstrap xbzSupplierBootstrap;

    @Autowired
    private XbzCatalogSyncRepository xbzCatalogSyncRepository;

    @Test
    void configuresTwoCompaniesViaEnvWithoutDuplicatingXbzSupplierAndSupportsSync() {
        var adminDvr = register();
        long companyDvr = company(adminDvr);
        trackCatalogCompany(companyDvr);

        var adminEmp2 = register();
        long companyEmp2 = company(adminEmp2);
        trackCatalogCompany(companyEmp2);

        // Create a manual supplier on DVR to ensure it is preserved
        assertThat(call(adminDvr, HttpMethod.POST, PATH, Map.of("name", "Fornecedor Manual DVR"), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);

        jdbc.update("update companies set code = 'DVR' where id = ?", companyDvr);
        jdbc.update("update companies set code = 'EMP2' where id = ?", companyEmp2);

        try {
            // Simulate API startup + restart (idempotent bootstrap)
            int firstRun = xbzSupplierBootstrap.provisionConfiguredCompanies();
            int secondRun = xbzSupplierBootstrap.provisionConfiguredCompanies();
            assertThat(firstRun).isGreaterThanOrEqualTo(2);
            assertThat(secondRun).isGreaterThanOrEqualTo(2);

            Long dvrXbzCount = jdbc.queryForObject(
                    "select count(*) from suppliers where company_id = ? and integration_type = 'XBZ'",
                    Long.class, companyDvr);
            Long emp2XbzCount = jdbc.queryForObject(
                    "select count(*) from suppliers where company_id = ? and integration_type = 'XBZ'",
                    Long.class, companyEmp2);
            Long dvrManualCount = jdbc.queryForObject(
                    "select count(*) from suppliers where company_id = ? and name = 'Fornecedor Manual DVR'",
                    Long.class, companyDvr);
            assertThat(dvrXbzCount).isEqualTo(1L);
            assertThat(emp2XbzCount).isEqualTo(1L);
            assertThat(dvrManualCount).isEqualTo(1L);

            // Check XBZ read-only server-managed status (no secret leakage)
            var dvrXbz = call(adminDvr, HttpMethod.GET, XBZ, null, JsonNode.class);
            assertThat(dvrXbz.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(dvrXbz.getBody().path("settings").path("hasToken").asBoolean()).isTrue();
            assertThat(dvrXbz.getBody().path("settings").path("managedByServer").asBoolean()).isTrue();
            assertThat(dvrXbz.getBody().path("settings").path("configurationIncomplete").asBoolean()).isFalse();
            assertThat(dvrXbz.getBody().toString()).doesNotContain("secret-xbz-dvr-042");
            long dvrSupplierId = dvrXbz.getBody().path("supplierId").asLong();
            assertThat(dvrSupplierId).isPositive();

            // Reject manual PUT/DELETE when managed by server
            assertThat(call(adminDvr, HttpMethod.PUT, XBZ,
                    Map.of("authenticationCnpj", "99999999000199", "token", "override"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(call(adminDvr, HttpMethod.DELETE, XBZ, null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            // Scheduled targets include both env-configured companies
            var targetCompanyIds = xbzCatalogSyncRepository.configuredTargets().stream()
                    .map(XbzCatalogSyncRepository.Target::companyId)
                    .toList();
            assertThat(targetCompanyIds).contains(companyDvr, companyEmp2);

            // Sync Now works with env credentials
            simulator.status = 200;
            var syncResponse = sync(new Tenant(adminDvr, companyDvr, dvrSupplierId));
            assertThat(syncResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(simulator.calls.get()).isGreaterThanOrEqualTo(1);
        } finally {
            jdbc.update("update companies set code = null where id in (?, ?)", companyDvr, companyEmp2);
        }
    }

    @Test
    void signalsIncompleteEnvConfigWithoutMixingWithDatabaseCredentials() {
        var adminInc = register();
        long companyInc = company(adminInc);
        trackCatalogCompany(companyInc);

        // Save valid DB credentials BEFORE assigning company code
        assertThat(call(adminInc, HttpMethod.PUT, XBZ,
                Map.of("authenticationCnpj", "33333333000133", "token", "db-xbz-token"), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Assign code INC which has partial env vars (XBZ_API_KEY_INC without CNPJ)
        jdbc.update("update companies set code = 'INC' where id = ?", companyInc);

        try {
            var xbzStatus = call(adminInc, HttpMethod.GET, XBZ, null, JsonNode.class);
            assertThat(xbzStatus.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(xbzStatus.getBody().path("settings").path("managedByServer").asBoolean()).isTrue();
            assertThat(xbzStatus.getBody().path("settings").path("hasToken").asBoolean()).isFalse();
            assertThat(xbzStatus.getBody().path("settings").path("configurationIncomplete").asBoolean()).isTrue();
            assertThat(xbzStatus.getBody().path("settings").path("configurationMessage").asText()).contains("XBZ_CNPJ_INC");

            // Must NOT be included in scheduled XBZ sync targets when env is incomplete
            var targetCompanyIds = xbzCatalogSyncRepository.configuredTargets().stream()
                    .map(XbzCatalogSyncRepository.Target::companyId)
                    .toList();
            assertThat(targetCompanyIds).doesNotContain(companyInc);
        } finally {
            jdbc.update("update companies set code = null where id = ?", companyInc);
        }
    }

    @Test
    void ownSiteChannelIsIndependentPerCompany() {
        var adminA = register();
        long companyA = company(adminA);
        trackCatalogCompany(companyA);
        var regularA = asRegularUser(register());

        var adminB = register();
        long companyB = company(adminB);
        trackCatalogCompany(companyB);

        long categoryA = call(adminA, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas A 042"), JsonNode.class)
                .getBody().path("id").asLong();
        long supplierA = call(adminA, HttpMethod.POST, PATH, Map.of("name", "Fornecedor A 042"), JsonNode.class)
                .getBody().path("id").asLong();
        long categoryB = call(adminB, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas B 042"), JsonNode.class)
                .getBody().path("id").asLong();
        long supplierB = call(adminB, HttpMethod.POST, PATH, Map.of("name", "Fornecedor B 042"), JsonNode.class)
                .getBody().path("id").asLong();

        // Create an active manual product on Company A (and clear sale_price to verify consultative/null price is allowed)
        var createdA = call(adminA, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Site Próprio A",
                "reference", "CSP-A-042",
                "basePrice", 10.00,
                "categoryId", categoryA,
                "supplierId", supplierA
        ), JsonNode.class);
        assertThat(createdA.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Create an active manual product on Company B
        var createdB = call(adminB, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Site Próprio B",
                "reference", "CSP-B-042",
                "basePrice", 10.00,
                "categoryId", categoryB,
                "supplierId", supplierB
        ), JsonNode.class);
        assertThat(createdB.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        try {
            long productA = call(adminA, HttpMethod.GET, "/api/catalog?q=CSP-A-042", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            jdbc.update("update catalog_company_products set sale_price = null where company_id = ? and product_id = ?", companyA, productA);

            // Regular user cannot publish or withdraw
            assertThat(call(regularA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

            // Publish Product A on Own Site
            var published = call(adminA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, JsonNode.class);
            assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(published.getBody().path("ownSitePublished").asBoolean()).isTrue();
            assertThat(published.getBody().path("ownSitePublishedAt").asText()).isNotBlank();

            // Verify catalog reflects ownSitePublished = true on A and false on B
            var catalogA = call(adminA, HttpMethod.GET, "/api/catalog?q=CSP-A-042", null, JsonNode.class);
            assertThat(catalogA.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode itemA = catalogA.getBody().path("items").get(0);
            assertThat(itemA.path("ownSitePublished").asBoolean()).isTrue();

            var catalogB = call(adminB, HttpMethod.GET, "/api/catalog?q=CSP-B-042", null, JsonNode.class);
            assertThat(catalogB.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(catalogB.getBody().path("items").get(0).path("ownSitePublished").asBoolean()).isFalse();

            var withdrawn = call(adminA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/retirar", null, JsonNode.class);
            assertThat(withdrawn.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(withdrawn.getBody().path("ownSitePublished").asBoolean()).isFalse();

            var catalogAAfter = call(adminA, HttpMethod.GET, "/api/catalog?q=CSP-A-042", null, JsonNode.class);
            JsonNode itemAAfter = catalogAAfter.getBody().path("items").get(0);
            assertThat(itemAAfter.path("ownSitePublished").asBoolean()).isFalse();

            // Inactive product cannot be published on Own Site
            jdbc.update("update catalog_products set active = false where id = ?", productA);
            assertThat(call(adminA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            // Cross-tenant isolation: Company B cannot publish Company A's product
            assertThat(call(adminB, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        } finally {
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from categories where company_id in (?, ?)", companyA, companyB);
        }
    }
}
