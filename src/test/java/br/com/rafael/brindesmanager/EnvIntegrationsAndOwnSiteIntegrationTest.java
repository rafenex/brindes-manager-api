package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient;
import br.com.rafael.brindesmanager.service.XbzSupplierBootstrap;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@TestPropertySource(properties = {
        "XBZ_CNPJ_DVR=11111111000111",
        "XBZ_API_KEY_DVR=secret-xbz-dvr-042",
        "LOJA_INTEGRADA_TOKEN_DVR=secret-loja-dvr-042",
        "LOJA_INTEGRADA_TOKEN_EXPIRES_ON_DVR=2099-12-31",
        "XBZ_CNPJ_EMP2=22222222000122",
        "XBZ_API_KEY_EMP2=secret-xbz-emp2-042",
        "LOJA_INTEGRADA_TOKEN_EMP2=secret-loja-emp2-042",
        "XBZ_API_KEY_INC=secret-xbz-inc-only-key",
        "LOJA_INTEGRADA_TOKEN_EXPIRES_ON_INC=2099-12-31"
})
class EnvIntegrationsAndOwnSiteIntegrationTest extends XbzCatalogTestFixtures {

    private static final String XBZ = "/api/integrations/xbz";
    private static final String LOJA = "/api/integrations/loja-integrada";

    @Autowired
    private XbzSupplierBootstrap xbzSupplierBootstrap;

    @Autowired
    private XbzCatalogSyncRepository xbzCatalogSyncRepository;

    @MockitoBean
    private LojaIntegradaClient lojaClient;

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

            // Check Loja Integrada read-only server-managed status (no secret leakage)
            var dvrLoja = call(adminDvr, HttpMethod.GET, LOJA, null, JsonNode.class);
            assertThat(dvrLoja.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(dvrLoja.getBody().path("configured").asBoolean()).isTrue();
            assertThat(dvrLoja.getBody().path("managedByServer").asBoolean()).isTrue();
            assertThat(dvrLoja.getBody().path("configurationIncomplete").asBoolean()).isFalse();
            assertThat(dvrLoja.getBody().toString()).doesNotContain("secret-loja-dvr-042");

            // Reject manual PUT/DELETE when managed by server
            assertThat(call(adminDvr, HttpMethod.PUT, XBZ,
                    Map.of("authenticationCnpj", "99999999000199", "token", "override"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(call(adminDvr, HttpMethod.DELETE, XBZ, null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(call(adminDvr, HttpMethod.PUT, LOJA,
                    Map.of("token", "override"), JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(call(adminDvr, HttpMethod.DELETE, LOJA, null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            // Test Loja Integrada connection uses each company's isolated env token
            when(lojaClient.test("secret-loja-dvr-042")).thenReturn(LojaIntegradaClient.Outcome.CONNECTED);
            when(lojaClient.test("secret-loja-emp2-042")).thenReturn(LojaIntegradaClient.Outcome.CONNECTED);
            assertThat(call(adminDvr, HttpMethod.POST, LOJA + "/test", null, JsonNode.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            assertThat(call(adminEmp2, HttpMethod.POST, LOJA + "/test", null, JsonNode.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            verify(lojaClient).test("secret-loja-dvr-042");
            verify(lojaClient).test("secret-loja-emp2-042");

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
        assertThat(call(adminInc, HttpMethod.PUT, LOJA,
                Map.of("token", "db-loja-token", "expiresOn", "2099-12-31"), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Assign code INC which has partial env vars (XBZ_API_KEY_INC without CNPJ; LOJA expiresOn without token)
        jdbc.update("update companies set code = 'INC' where id = ?", companyInc);

        try {
            var xbzStatus = call(adminInc, HttpMethod.GET, XBZ, null, JsonNode.class);
            assertThat(xbzStatus.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(xbzStatus.getBody().path("settings").path("managedByServer").asBoolean()).isTrue();
            assertThat(xbzStatus.getBody().path("settings").path("hasToken").asBoolean()).isFalse();
            assertThat(xbzStatus.getBody().path("settings").path("configurationIncomplete").asBoolean()).isTrue();
            assertThat(xbzStatus.getBody().path("settings").path("configurationMessage").asText()).contains("XBZ_CNPJ_INC");

            var lojaStatus = call(adminInc, HttpMethod.GET, LOJA, null, JsonNode.class);
            assertThat(lojaStatus.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(lojaStatus.getBody().path("managedByServer").asBoolean()).isTrue();
            assertThat(lojaStatus.getBody().path("configured").asBoolean()).isFalse();
            assertThat(lojaStatus.getBody().path("configurationIncomplete").asBoolean()).isTrue();
            assertThat(lojaStatus.getBody().path("configurationMessage").asText()).contains("LOJA_INTEGRADA_TOKEN_INC");

            // Must NOT be included in scheduled XBZ sync targets when env is incomplete
            var targetCompanyIds = xbzCatalogSyncRepository.configuredTargets().stream()
                    .map(XbzCatalogSyncRepository.Target::companyId)
                    .toList();
            assertThat(targetCompanyIds).doesNotContain(companyInc);
        } finally {
            jdbc.update("update companies set code = null where id = ?", companyInc);
            jdbc.update("delete from loja_integrada_settings where company_id = ?", companyInc);
        }
    }

    @Test
    void ownSiteChannelIsIndependentPerCompanyAndFromLojaIntegrada() {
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

            // Verify catalog reflects ownSitePublished = true on A, NOT_PUBLISHED on Loja Integrada, and false on B
            var catalogA = call(adminA, HttpMethod.GET, "/api/catalog?q=CSP-A-042", null, JsonNode.class);
            assertThat(catalogA.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode itemA = catalogA.getBody().path("items").get(0);
            assertThat(itemA.path("ownSitePublished").asBoolean()).isTrue();
            assertThat(itemA.path("publicationStatus").asText()).isEqualTo("NOT_PUBLISHED");

            var catalogB = call(adminB, HttpMethod.GET, "/api/catalog?q=CSP-B-042", null, JsonNode.class);
            assertThat(catalogB.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(catalogB.getBody().path("items").get(0).path("ownSitePublished").asBoolean()).isFalse();

            // Simulate Loja Integrada PUBLISHED state on Product A, then withdraw from Own Site
            jdbc.update("""
                    insert into loja_publications (company_id, product_id, status, external_id, attempted_at)
                    values (?, ?, 'PUBLISHED', 999042, clock_timestamp())
                    on conflict (company_id, product_id) do update set status = 'PUBLISHED', external_id = 999042
                    """, companyA, productA);

            var withdrawn = call(adminA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/retirar", null, JsonNode.class);
            assertThat(withdrawn.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(withdrawn.getBody().path("ownSitePublished").asBoolean()).isFalse();

            // Loja Integrada remains PUBLISHED while ownSitePublished is false
            var catalogAAfter = call(adminA, HttpMethod.GET, "/api/catalog?q=CSP-A-042", null, JsonNode.class);
            JsonNode itemAAfter = catalogAAfter.getBody().path("items").get(0);
            assertThat(itemAAfter.path("ownSitePublished").asBoolean()).isFalse();
            assertThat(itemAAfter.path("publicationStatus").asText()).isEqualTo("PUBLISHED");

            // Inactive product cannot be published on Own Site
            jdbc.update("update catalog_products set active = false where id = ?", productA);
            assertThat(call(adminA, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            // Cross-tenant isolation: Company B cannot publish Company A's product
            assertThat(call(adminB, HttpMethod.POST, "/api/catalog/" + productA + "/site-proprio/publicar", null, String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        } finally {
            jdbc.update("delete from loja_publications where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from categories where company_id in (?, ?)", companyA, companyB);
        }
    }
}
