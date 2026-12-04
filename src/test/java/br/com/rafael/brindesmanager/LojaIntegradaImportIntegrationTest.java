package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.LojaIntegradaClient;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Catalog;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.CatalogResult;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Category;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Image;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Outcome;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Product;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LojaIntegradaImportIntegrationTest extends CatalogIntegrationSupport {
    private static final String ROUTE = "/api/integrations/loja-integrada";
    private static final String TOKEN = "fictional-loja-import-token-023";
    private static final String OTHER_TOKEN = "fictional-loja-import-token-023-other";

    @MockitoBean
    private LojaIntegradaClient client;

    private final List<Long> settingsCompanies = new ArrayList<>();

    @Override
    public br.com.rafael.brindesmanager.dto.response.AuthResponse register() {
        var user = super.register();
        settingsCompanies.add(company(user));
        return user;
    }

    @AfterEach
    void removeLojaIntegradaSettings() {
        for (long company : settingsCompanies) {
            jdbc.update("delete from loja_integrada_settings where company_id = ?", company);
        }
    }

    private void configure(String token, String personalToken) {
        var saved = call(token, HttpMethod.PUT, ROUTE,
                new TestSettings(personalToken, LocalDate.now(ZoneId.of("America/Sao_Paulo")).toString()));
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private JsonNode importProducts(String token, long supplierId) {
        return call(token, HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplierId)).getBody();
    }

    private static Product simple(long id, String sku, String name, String description, long categoryId,
                                  BigDecimal price) {
        return new Product(id, sku, name, description, true, false, List.of(categoryId),
                List.of(new Image("https://cdn.example.test/" + id + "-large.jpg", true, 0),
                        new Image("https://cdn.example.test/" + id + "-second.jpg", false, 1)),
                price, List.of());
    }

    private static Catalog catalog() {
        Product shirt = simple(100L, "SKU-SHIRT", "Camiseta", "<p>Camiseta <b>azul</b></p>", 1L,
                new BigDecimal("29.90"));
        Product mug = new Product(200L, "SKU-MUG", "Caneca", "Caneca personalizada", true, false, List.of(2L),
                List.of(new Image("https://cdn.example.test/200-large.jpg", true, 0)), new BigDecimal("19.90"),
                List.of(
                        new Product(201L, "SKU-MUG-P", "Caneca pequena", "Caneca pequena", true, false,
                                List.of(), List.of(new Image("https://cdn.example.test/201-large.jpg", true, 0)),
                                new BigDecimal("19.90"), List.of()),
                        new Product(202L, null, "Caneca grande", null, true, false,
                                List.of(), List.of(), new BigDecimal("24.90"), List.of())));
        return new Catalog(List.of(new Category(1L, "Camisetas"), new Category(2L, "Canecas")),
                List.of(shirt, mug));
    }

    @Test
    void importsProductsVariationsCategoriesAndDoesNotDuplicateOnRepeat() {
        var tenant = fixture();
        long supplier = manualSupplier(tenant.token());
        configure(tenant.token(), TOKEN);
        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.CONNECTED, catalog()));

        var first = importProducts(tenant.token(), supplier);
        assertThat(first.path("importedProducts").asInt()).isEqualTo(2);
        assertThat(first.path("importedVariants").asInt()).isEqualTo(3);
        assertThat(first.path("createdCategories").asInt()).isEqualTo(2);
        assertThat(first.path("skippedExisting").asInt()).isZero();
        assertThat(first.path("skippedConflicts").asInt()).isZero();

        var page = call(tenant.token(), HttpMethod.GET, "/api/catalog?source=LOJA_INTEGRADA&size=50", null);
        assertThat(page.getBody().path("totalItems").asInt()).isEqualTo(2);
        JsonNode shirt = page.getBody().path("items").get(0);
        assertThat(shirt.path("source").asText()).isEqualTo("LOJA_INTEGRADA");
        assertThat(shirt.path("description").asText()).isEqualTo("Camiseta azul");
        assertThat(shirt.path("imageUrls").size()).isEqualTo(2);
        JsonNode mug = page.getBody().path("items").get(1);
        assertThat(mug.path("variants").size()).isEqualTo(2);
        assertThat(mug.path("variants").get(0).path("name").asText()).isEqualTo("Caneca pequena");
        assertThat(mug.path("variants").get(0).path("sourcePrice").decimalValue())
                .isEqualByComparingTo("19.90");
        assertThat(mug.path("variants").get(1).path("name").asText()).isEqualTo("Caneca grande");
        assertThat(mug.path("variants").get(1).path("sourcePrice").decimalValue())
                .isEqualByComparingTo("24.90");

        long storedProducts = jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'LOJA_INTEGRADA'
                """, Long.class, tenant.company());
        assertThat(storedProducts).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_variants where owner_company_id = ?
                """, Long.class, tenant.company())).isEqualTo(3);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_products where company_id = ? and supplier_id = ?
                """, Long.class, tenant.company(), supplier)).isEqualTo(2);

        var second = importProducts(tenant.token(), supplier);
        assertThat(second.path("importedProducts").asInt()).isZero();
        assertThat(second.path("importedVariants").asInt()).isZero();
        assertThat(second.path("skippedExisting").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'LOJA_INTEGRADA'
                """, Long.class, tenant.company())).isEqualTo(2);

        var status = call(tenant.token(), HttpMethod.GET, ROUTE, null).getBody();
        assertThat(status.path("lastImport").path("importedProducts").asInt()).isZero();
        assertThat(status.path("lastImport").path("importedVariants").asInt()).isZero();
        assertThat(status.path("lastImport").path("skipped").asInt()).isEqualTo(2);
        assertThat(status.path("lastImport").path("importedAt").isTextual()).isTrue();
        verify(client, never()).test(anyString());
    }

    @Test
    void skipsReferenceConflictsWithoutChangingTheExistingProduct() {
        var tenant = fixture();
        long supplier = manualSupplier(tenant.token());
        var existing = createProduct(tenant.token(), "SKU-SHIRT", "Produto manual", new BigDecimal("99.00"), "Manual");
        configure(tenant.token(), TOKEN);
        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.CONNECTED, catalog()));

        var result = importProducts(tenant.token(), supplier);
        assertThat(result.path("importedProducts").asInt()).isEqualTo(1);
        assertThat(result.path("skippedConflicts").asInt()).isEqualTo(1);

        var unchanged = call(tenant.token(), HttpMethod.GET, "/api/products/" + existing.path("id").asLong(), null);
        assertThat(unchanged.getBody().path("name").asText()).isEqualTo("Produto manual");
        assertThat(unchanged.getBody().path("basePrice").decimalValue()).isEqualByComparingTo("99.00");
    }

    @Test
    void rejectsMissingCredentialInvalidSupplierAndProviderFailuresWithoutPartialData() {
        var tenant = fixture();
        long supplier = manualSupplier(tenant.token());

        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        configure(tenant.token(), TOKEN);
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", 999999)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        var other = fixture();
        long foreignSupplier = manualSupplier(other.token());
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", foreignSupplier)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        long integratedSupplier = seed(tenant.company(), "Fornecedor integrado", "XBZ", true);
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", integratedSupplier)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.RATE_LIMITED, null));
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.REJECTED, null));
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);

        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.INVALID_RESPONSE, null));
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);

        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.UNAVAILABLE, null));
        assertThat(call(tenant.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);

        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'LOJA_INTEGRADA'
                """, Long.class, tenant.company())).isZero();

        var regular = asRegularUser(fixture().user());
        assertThat(call(regular.token(), HttpMethod.POST, ROUTE + "/import",
                java.util.Map.of("supplierId", supplier)).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void keepsCataloguesIsolatedBetweenCompaniesImportingTheSameStore() {
        var first = fixture();
        var second = fixture();
        configure(first.token(), TOKEN);
        configure(second.token(), OTHER_TOKEN);
        when(client.readCatalog(TOKEN)).thenReturn(new CatalogResult(Outcome.CONNECTED, catalog()));
        when(client.readCatalog(OTHER_TOKEN)).thenReturn(new CatalogResult(Outcome.CONNECTED, catalog()));

        importProducts(first.token(), manualSupplier(first.token()));
        importProducts(second.token(), manualSupplier(second.token()));

        var firstPage = call(first.token(), HttpMethod.GET, "/api/catalog?source=LOJA_INTEGRADA&size=50", null);
        var secondPage = call(second.token(), HttpMethod.GET, "/api/catalog?source=LOJA_INTEGRADA&size=50", null);
        assertThat(firstPage.getBody().path("totalItems").asInt()).isEqualTo(2);
        assertThat(secondPage.getBody().path("totalItems").asInt()).isEqualTo(2);
        assertThat(firstPage.getBody().path("items").get(0).path("id").asLong())
                .isNotEqualTo(secondPage.getBody().path("items").get(0).path("id").asLong());
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'LOJA_INTEGRADA'
                """, Long.class, first.company())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'LOJA_INTEGRADA'
                """, Long.class, second.company())).isEqualTo(2);
    }

    private record TestSettings(String token, String expiresOn) {
        @Override
        public String toString() {
            return "Loja Integrada import test request";
        }
    }
}
