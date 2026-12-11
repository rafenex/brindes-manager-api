package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.dto.response.CategoryResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProductCategoryIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired br.com.rafael.brindesmanager.repository.CompanyRepository companyRepository;
    @Autowired br.com.rafael.brindesmanager.repository.AppUserRepository appUserRepository;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    @Autowired br.com.rafael.brindesmanager.security.JwtService jwtService;
    private final List<Long> companies = new ArrayList<>();

    @AfterEach
    void removeFixtures() {
        for (Long company : companies) {
            jdbc.update("delete from catalog_company_variants where company_id = ?", company);
            jdbc.update("delete from catalog_company_products where company_id = ?", company);
            jdbc.update("delete from catalog_variants where owner_company_id = ?", company);
            jdbc.update("delete from catalog_products where owner_company_id = ?", company);
            jdbc.update("delete from products where company_id = ?", company);
            jdbc.update("delete from categories where company_id = ?", company);
            jdbc.update("delete from suppliers where company_id = ?", company);
            jdbc.update("delete from app_users where company_id = ?", company);
            jdbc.update("delete from companies where id = ?", company);
        }
    }

    @Test
    void onlyInactivatesCategoriesWithoutProductsWithinTheCurrentCompany() {
        var owner = register();
        var other = register();
        var product = create(owner, "LINKED", Map.of("newCategoryName", "Vinculada")).getBody();
        String linked = "/api/categories/" + product.categoryId();
        assertThat(categoryRequest(other, HttpMethod.DELETE, linked, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(categoryRequest(owner, HttpMethod.DELETE, linked, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(categoryRequest(owner, HttpMethod.DELETE, "/api/products/" + product.id(), null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        var blocked = categoryRequest(owner, HttpMethod.DELETE, linked, null, String.class);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).contains("possui produtos vinculados");
        assertThat(categoryRequest(owner, HttpMethod.GET, linked, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        var empty = categoryRequest(owner, HttpMethod.POST, "/api/categories", Map.of("name", "Sem produtos"),
                CategoryResponse.class).getBody();
        String unused = "/api/categories/" + empty.id();
        assertThat(categoryRequest(owner, HttpMethod.DELETE, unused, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(categoryRequest(owner, HttpMethod.GET, unused, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private <T> ResponseEntity<T> categoryRequest(AuthResponse owner, HttpMethod method, String path,
                                                  Object body, Class<T> type) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.exchange(path, method, new HttpEntity<>(body, headers), type);
    }

    @Test
    void createsAndSelectsWithinTheCurrentCompany() {
        AuthResponse owner = register();
        AuthResponse other = register();
        var created = create(owner, "P1", Map.of("newCategoryName", "  Canecas  "));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ProductResponse product = created.getBody();
        assertThat(product.categoryName()).isEqualTo("Canecas");
        assertThat(create(owner, "P2", Map.of("categoryId", product.categoryId())).getBody().categoryId())
                .isEqualTo(product.categoryId());
        assertThat(create(other, "P3", Map.of("categoryId", product.categoryId())).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(create(other, "P3", Map.of("newCategoryName", "Canecas")).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        jdbc.update("update categories set active = false where id = ?", product.categoryId());
        assertThat(create(owner, "P4", Map.of("newCategoryName", "canecas")).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(create(owner, "P4", Map.of("categoryId", product.categoryId())).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(create(owner, "P4", Map.of("categoryId", product.categoryId(), "newCategoryName", "Nova"))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(create(owner, "P4", Map.of("newCategoryName", "  ")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(create(owner, "P4", Map.of("newCategoryName", "x".repeat(101))).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rollsBackTheCategoryWhenProductInsertFails() {
        AuthResponse owner = register();
        var failed = create(owner, "OVERFLOW", Map.of("newCategoryName", "Rollback", "basePrice", 100_000_000));
        assertThat(failed.getStatusCode().isError()).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from categories where company_id = ?",
                Long.class, companies.getFirst())).isZero();
    }

    @Test
    void concurrentNamesLeaveOneCategoryAndOneProduct() throws Exception {
        AuthResponse owner = register();
        var first = CompletableFuture.supplyAsync(() -> create(owner, "C1", Map.of("newCategoryName", "Ecobags")));
        var second = CompletableFuture.supplyAsync(() -> create(owner, "C2", Map.of("newCategoryName", " ECOBAGS ")));
        assertThat(List.of(first.get(10, TimeUnit.SECONDS).getStatusCode(),
                second.get(10, TimeUnit.SECONDS).getStatusCode()))
                .containsExactlyInAnyOrder(HttpStatus.CREATED, HttpStatus.CONFLICT);
        Long company = companies.getFirst();
        assertThat(jdbc.queryForObject("select count(*) from categories where company_id = ?", Long.class, company))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where source = 'MANUAL' and owner_company_id = ?
                """, Long.class, company)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from products where company_id = ?", Long.class, company))
                .isZero();
    }

    private AuthResponse register() {
        String key = UUID.randomUUID().toString();
        AuthResponse owner = TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Admin de teste", "Empresa " + key, key + "@example.test", "test-password",
                br.com.rafael.brindesmanager.enums.UserRole.ADMIN);
        companies.add(jdbc.queryForObject("select company_id from app_users where id = ?", Long.class, owner.userId()));
        jdbc.update("insert into suppliers (company_id, name, integration_type, created_at) values (?, 'Teste', 'MANUAL', now())", companies.getLast());
        return owner;
    }

    private ResponseEntity<ProductResponse> create(AuthResponse owner, String ref, Map<String, Object> options) {
        var body = new HashMap<String, Object>(Map.of("reference", ref, "name", "Produto " + ref, "basePrice", 10));
        body.put("supplierId", jdbc.queryForObject("select s.id from suppliers s join app_users u on u.company_id = s.company_id where u.id = ?", Long.class, owner.userId()));
        body.putAll(options);
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.exchange("/api/products", HttpMethod.POST, new HttpEntity<>(body, headers), ProductResponse.class);
    }
}
