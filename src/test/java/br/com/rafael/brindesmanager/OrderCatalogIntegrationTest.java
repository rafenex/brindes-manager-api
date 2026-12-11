package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderCatalogIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired br.com.rafael.brindesmanager.repository.CompanyRepository companyRepository;
    @Autowired br.com.rafael.brindesmanager.repository.AppUserRepository appUserRepository;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    @Autowired br.com.rafael.brindesmanager.security.JwtService jwtService;
    private final List<Long> companies = new ArrayList<>();

    @AfterEach
    void clean() {
        for (Long company : companies) {
            jdbc.update("delete from order_items where order_id in (select id from customer_orders where company_id = ?)", company);
            jdbc.update("delete from customer_orders where company_id = ?", company);
            jdbc.update("delete from catalog_company_variants where company_id = ?", company);
            jdbc.update("delete from catalog_company_products where company_id = ?", company);
            jdbc.update("delete from catalog_variants where owner_company_id = ?", company);
            jdbc.update("delete from catalog_products where owner_company_id = ?", company);
            for (String table : List.of("products", "categories", "customers", "suppliers", "app_users", "companies")) {
                jdbc.update("delete from " + table + " where " + (table.equals("companies") ? "id" : "company_id") + " = ?", company);
            }
        }
    }

    @Test
    void returnsCustomerCompanyOnListedAndUpdatedOrders() {
        var owner = fixture();
        var other = fixture();
        var created = order(owner, List.of(item("p1")), List.of(product(owner, "p1", "LIST-1")));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = created.getBody().path("id").asLong();

        var listed = call(owner.token(), HttpMethod.GET, "/api/orders", null);
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody().size()).isEqualTo(1);
        assertThat(listed.getBody().get(0).path("id").asLong()).isEqualTo(id);
        assertThat(listed.getBody().get(0).path("customerCompanyName").asText()).isEqualTo("Cliente");
        assertThat(listed.getBody().get(0).path("customerName").asText()).isEqualTo("Contato");

        var updated = call(owner.token(), HttpMethod.PATCH, "/api/orders/" + id + "/status",
                Map.of("status", "APPROVED"));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().path("customerCompanyName").asText()).isEqualTo("Cliente");
        assertThat(updated.getBody().path("customerName").asText()).isEqualTo("Contato");

        var otherList = call(other.token(), HttpMethod.GET, "/api/orders", null);
        assertThat(otherList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(otherList.getBody().size()).isZero();
    }

    @Test
    void savesDraftCustomerWithCatalogAndRollsBackWhenLaterCatalogWriteFails() {
        var fixture = fixture();
        var draft = Map.of("companyName", "Cliente do pedido", "postalCode", "01001-000");
        var body = Map.of("customerDraft", draft, "items", List.of(item("p1"), item("p2")),
                "productDrafts", List.of(product(fixture, "p1", "SAME"), product(fixture, "p2", "same")),
                "categoryDrafts", List.of(Map.of("key", "c", "name", "Categoria nova")));
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", body).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("customers", fixture)).isEqualTo(1);
        for (String table : List.of("products", "categories", "customer_orders")) {
            assertThat(count(table, fixture)).isZero();
        }

        var valid = new java.util.HashMap<String, Object>(body);
        valid.put("productDrafts", List.of(product(fixture, "p1", "FIRST"), product(fixture, "p2", "SECOND")));
        valid.put("customerId", fixture.customer());
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", valid).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        valid.remove("customerId");
        valid.put("customerDraft", Map.of("companyName", ""));
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", valid).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        valid.put("customerDraft", draft);
        var saved = call(fixture.token(), HttpMethod.POST, "/api/orders", valid);
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long customerId = saved.getBody().path("customerId").asLong();
        assertThat(customerId).isNotEqualTo(fixture.customer());
        var reloaded = call(fixture.token(), HttpMethod.GET,
                "/api/orders/" + saved.getBody().path("id").asLong(), null);
        assertThat(reloaded.getBody().path("customerId").asLong()).isEqualTo(customerId);
        assertThat(count("customers", fixture)).isEqualTo(2);
        assertThat(manualProducts(fixture)).isEqualTo(2);
        assertThat(count("categories", fixture)).isEqualTo(1);
    }

    @Test
    void reusesDraftsAndKeepsLegacyCreateAndEdit() {
        var fixture = fixture();
        var created = order(fixture, List.of(item("p1"), item("p1"), item("p2")),
                List.of(product(fixture, "p1", "REF1"), product(fixture, "p2", "REF2")));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode items = created.getBody().path("items");
        assertThat(items.size()).isEqualTo(3);
        assertThat(items.get(0).path("productId")).isEqualTo(items.get(1).path("productId"));
        assertThat(created.getBody().path("totalAmount").isNull()).isTrue();
        assertThat(count("categories", fixture)).isEqualTo(1);
        assertThat(manualProducts(fixture)).isEqualTo(2);

        var legacy = Map.of("customerId", fixture.customer(), "items",
                List.of(Map.of("productId", items.get(0).path("productId").asLong(), "quantity", 1)));
        var legacyOrder = call(fixture.token(), HttpMethod.POST, "/api/orders", legacy);
        assertThat(legacyOrder.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var updated = call(fixture.token(), HttpMethod.PUT,
                "/api/orders/" + legacyOrder.getBody().path("id").asLong(), legacy);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(manualProducts(fixture)).isEqualTo(2);
    }

    @Test
    void updatesOrderWithCatalogAndRollsBackOnAnInvalidExistingProduct() {
        var fixture = fixture();
        var original = order(fixture, List.of(item("p1")), List.of(product(fixture, "p1", "ORIGINAL")));
        assertThat(original.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String path = "/api/orders/" + original.getBody().path("id").asLong();
        long productId = original.getBody().path("items").get(0).path("productId").asLong();
        var body = new java.util.HashMap<String, Object>(Map.of("customerId", fixture.customer(),
                "productDrafts", List.of(product(fixture, "p2", "NOVO")),
                "categoryDrafts", List.of(Map.of("key", "c", "name", "Categoria nova")),
                "items", List.of(item("p2"), Map.of("productId", Long.MAX_VALUE, "quantity", 1))));

        assertThat(call(fixture.token(), HttpMethod.PUT, path, body).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(manualProducts(fixture)).isEqualTo(1);
        assertThat(count("categories", fixture)).isEqualTo(1);
        assertThat(call(fixture.token(), HttpMethod.GET, path, null).getBody().path("items").size())
                .isEqualTo(1);

        body.put("items", List.of(Map.of("productId", productId, "quantity", 1), item("p2")));
        var updated = call(fixture.token(), HttpMethod.PUT, path, body);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().path("items").size()).isEqualTo(2);
        assertThat(updated.getBody().path("items").findValuesAsText("productReference"))
                .containsExactlyInAnyOrder("ORIGINAL", "NOVO");
        assertThat(manualProducts(fixture)).isEqualTo(2);
        assertThat(count("categories", fixture)).isEqualTo(2);
    }

    @Test
    void rejectsUnlinkedDraftsAndRollsBackAfterLaterConflict() {
        var fixture = fixture();
        var orphan = order(fixture, List.of(item("unknown")), List.of(product(fixture, "p1", "REF")));
        assertThat(orphan.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var conflict = order(fixture, List.of(item("p1"), item("p2")),
                List.of(product(fixture, "p1", "DUP"), product(fixture, "p2", "dup")));
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody().toString()).contains("dup");
        for (String table : List.of("categories", "products", "customer_orders")) {
            assertThat(count(table, fixture)).isZero();
        }
    }

    @Test
    void concurrentOrdersCreateOneCatalogAndOrdersCannotUseForeignIds() throws Exception {
        var fixture = fixture();
        var other = fixture();
        var first = CompletableFuture.supplyAsync(() ->
                order(fixture, List.of(item("p1")), List.of(product(fixture, "p1", "RACE1"))));
        var second = CompletableFuture.supplyAsync(() ->
                order(fixture, List.of(item("p2")), List.of(product(fixture, "p2", "RACE2"))));
        var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        assertThat(results.stream().map(ResponseEntity::getStatusCode).toList())
                .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
        long id = results.stream().filter(result -> result.getStatusCode().is2xxSuccessful()).findFirst()
                .orElseThrow().getBody().path("items").get(0).path("productId").asLong();
        assertThat(call(other.token(), HttpMethod.POST, "/api/orders", Map.of("customerId", other.customer(),
                "items", List.of(Map.of("productId", id, "quantity", 1)))).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(manualProducts(fixture)).isEqualTo(1);
        assertThat(count("categories", fixture)).isEqualTo(1);
        var foreignCustomer = Map.of("customerId", other.customer(),
                "items", List.of(Map.of("productId", id, "quantity", 1)));
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", foreignCustomer).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        jdbc.update("update customers set active = false where id = ?", fixture.customer());
        var inactiveCustomer = Map.of("customerId", fixture.customer(),
                "items", List.of(Map.of("productId", id, "quantity", 1)));
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", inactiveCustomer).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private long manualProducts(Fixture fixture) {
        return jdbc.queryForObject("""
                select count(*) from catalog_products where source = 'MANUAL' and owner_company_id = ?
                """, Long.class, fixture.company());
    }

    private long count(String table, Fixture fixture) {
        return jdbc.queryForObject("select count(*) from " + table + " where company_id = ?", Long.class, fixture.company());
    }

    private ResponseEntity<JsonNode> order(Fixture fixture, List<?> items, List<?> products) {
        return call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of("customerId", fixture.customer(),
                "items", items, "productDrafts", products, "categoryDrafts", List.of(Map.of("key", "c", "name", "Canecas"))));
    }

    private Map<String, Object> item(String key) {
        return Map.of("productDraftKey", key, "quantity", 1);
    }

    private Map<String, Object> product(Fixture fixture, String key, String reference) {
        return Map.of("key", key, "reference", reference, "name", reference, "basePrice", 10, "supplierId", fixture.supplier(), "categoryDraftKey", "c");
    }

    private Fixture fixture() {
        String key = UUID.randomUUID().toString();
        AuthResponse auth = TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Teste", key, key + "@example.test", "test-password",
                br.com.rafael.brindesmanager.enums.UserRole.ADMIN);
        Long company = jdbc.queryForObject("select company_id from app_users where id = ?", Long.class, auth.userId());
        companies.add(company);
        var customer = call(auth.token(), HttpMethod.POST, "/api/customers",
                Map.of("companyName", "Cliente", "name", "Contato"));
        assertThat(customer.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long supplier = jdbc.queryForObject("""
                insert into suppliers (company_id, name, integration_type, created_at)
                values (?, 'Fornecedor de teste', 'MANUAL', now()) returning id
                """, Long.class, company);
        return new Fixture(auth.token(), company, customer.getBody().path("id").asLong(), supplier);
    }

    private ResponseEntity<JsonNode> call(String token, HttpMethod method, String route, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return http.exchange(route, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private record Fixture(String token, long company, long customer, long supplier) {}
}
