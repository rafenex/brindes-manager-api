package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Apoio aos testes do catálogo canônico: empresa, cliente e produto manual.
 * A limpeza roda antes das limpezas do catálogo XBZ e do cadastro de fornecedores.
 */
public abstract class CatalogIntegrationSupport extends XbzCatalogTestFixtures {

    private final List<Long> catalogCompanies = new ArrayList<>();

    public record Fixture(AuthResponse user, long company, long customer) {
        public String token() {
            return user.token();
        }
    }

    @Override
    public Tenant tenant() {
        Tenant tenant = super.tenant();
        catalogCompanies.add(tenant.company());
        return tenant;
    }

    public Fixture fixture() {
        AuthResponse user = register();
        return fixture(user);
    }

    public Fixture fixture(Tenant tenant) {
        return fixture(tenant.user());
    }

    public Fixture fixture(AuthResponse user) {
        long company = company(user);
        catalogCompanies.add(company);
        var customer = call(user, HttpMethod.POST, "/api/customers",
                Map.of("companyName", "Cliente", "name", "Contato"), JsonNode.class);
        assertThat(customer.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return new Fixture(user, company, customer.getBody().path("id").asLong());
    }

    protected long manualSupplier(String token) {
        var suppliers = call(token, HttpMethod.GET, PATH, null).getBody();
        for (var supplier : suppliers) {
            if ("MANUAL".equals(supplier.path("integrationType").asText()) && supplier.path("active").asBoolean()) {
                return supplier.path("id").asLong();
            }
        }
        return call(token, HttpMethod.POST, PATH, request("Fornecedor de teste", "MANUAL")).getBody().path("id").asLong();
    }

    public JsonNode createProduct(Fixture fixture, String reference, String name, BigDecimal basePrice,
                                  String categoryName) {
        return createProduct(fixture.token(), reference, name, basePrice, categoryName);
    }

    public JsonNode createProduct(String token, String reference, String name, BigDecimal basePrice,
                                  String categoryName) {
        var response = call(token, HttpMethod.POST, "/api/products", Map.of(
                "reference", reference,
                "name", name,
                "description", "Descrição de " + name,
                "basePrice", basePrice,
                "supplierId", manualSupplier(token),
                "newCategoryName", categoryName));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    public JsonNode createProduct(String token, String reference, String name, BigDecimal basePrice,
                                  long categoryId) {
        var response = call(token, HttpMethod.POST, "/api/products", Map.of(
                "reference", reference,
                "name", name,
                "description", "Descrição de " + name,
                "basePrice", basePrice,
                "supplierId", manualSupplier(token),
                "categoryId", categoryId));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    public ResponseEntity<JsonNode> call(String token, HttpMethod method, String route, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return http.exchange(route, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    @AfterEach
    void cleanupCatalogFixtures() {
        for (Long company : catalogCompanies) {
            jdbc.update("delete from order_items where order_id in (select id from customer_orders where company_id = ?)",
                    company);
            jdbc.update("delete from customer_orders where company_id = ?", company);
            jdbc.update("delete from catalog_product_shares where company_id = ? or source_company_id = ?", company, company);
            jdbc.update("delete from catalog_product_shares where product_id in (select id from catalog_products where owner_company_id = ?)",
                    company);
            jdbc.update("delete from catalog_company_variants where company_id = ?", company);
            jdbc.update("delete from catalog_company_products where company_id = ?", company);
        }
        for (Long company : catalogCompanies) {
            jdbc.update("delete from catalog_variants where owner_company_id = ?", company);
            jdbc.update("delete from catalog_products where owner_company_id = ?", company);
            jdbc.update("delete from catalog_syncs where company_id = ?", company);
            jdbc.update("delete from products where company_id = ?", company);
            jdbc.update("delete from categories where company_id = ?", company);
            jdbc.update("delete from customers where company_id = ?", company);
        }
    }
}
