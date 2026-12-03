package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogQueryIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void sortsFilteredCatalogBeforePaginationWithUnknownValuesLast() {
        var owner = fixture();
        var other = fixture();
        long category = category(owner.token(), "Ordenação");
        long supplier = manualSupplier(owner.token());
        createWithSupplier(owner.token(), "SORT-A", "Zeta", supplier, category);
        createWithSupplier(owner.token(), "SORT-B", "Alfa", supplier, category);
        createWithSupplier(owner.token(), "SORT-C", "Meio", supplier, category);
        createWithSupplier(owner.token(), "SORT-D", "Aardvark", supplier, category);
        createProduct(other, "SORT-FOREIGN", "Alheio", BigDecimal.ZERO, "Outra categoria");
        setValues(owner.company(), "SORT-A", 5, 2, 3L);
        setValues(owner.company(), "SORT-B", 10, 4, 0L);
        setValues(owner.company(), "SORT-C", 10, 4, 7L);
        setValues(owner.company(), "SORT-D", null, null, null);
        long extraVariant = jdbc.queryForObject("""
                insert into catalog_variants(product_id, owner_company_id, reference)
                select id, owner_company_id, 'SORT-A-EXTRA' from catalog_products
                where owner_company_id = ? and reference = 'SORT-A' returning id
                """, Long.class, owner.company());
        jdbc.update("""
                insert into catalog_company_variants(company_id, variant_id, source_price, source_stock,
                    stock_reported_in_latest, confirmation_status)
                values (?, ?, 99, 4, true, 'PRESENT')
                """, owner.company(), extraVariant);

        String path = "/api/catalog?q=SORT&source=MANUAL&categoryId=" + category + "&supplierId=" + supplier;
        assertThat(sorted(owner.token(), path, "product", "asc")).containsExactly("SORT-D", "SORT-B", "SORT-C", "SORT-A");
        assertThat(sorted(owner.token(), path, "product", "desc")).containsExactly("SORT-A", "SORT-C", "SORT-B", "SORT-D");
        for (String field : List.of("originPrice", "salePrice")) {
            assertThat(sorted(owner.token(), path, field, "asc")).containsExactly("SORT-A", "SORT-B", "SORT-C", "SORT-D");
            assertThat(sorted(owner.token(), path, field, "desc")).containsExactly("SORT-B", "SORT-C", "SORT-A", "SORT-D");
        }
        assertThat(sorted(owner.token(), path, "stock", "asc")).containsExactly("SORT-B", "SORT-C", "SORT-A", "SORT-D");
        assertThat(sorted(owner.token(), path, "stock", "desc")).containsExactly("SORT-C", "SORT-A", "SORT-B", "SORT-D");
        assertThat(call(other.token(), HttpMethod.GET, path + "&sort=stock", null).getBody().path("items")).isEmpty();
        assertThat(call(owner.token(), HttpMethod.GET, path + "&sort=price", null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(owner.token(), HttpMethod.GET, path + "&direction=other", null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private List<String> sorted(String token, String path, String field, String direction) {
        var references = new ArrayList<String>();
        for (int page = 0; page < 4; page++) {
            var response = call(token, HttpMethod.GET,
                    path + "&size=1&page=" + page + "&sort=" + field + "&direction=" + direction, null);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody().path("totalItems").asInt()).isEqualTo(4);
            references.add(response.getBody().path("items").get(0).path("reference").asText());
        }
        return references;
    }

    private void setValues(long company, String reference, Integer sale, Integer origin, Long stock) {
        jdbc.update("""
                update catalog_company_products cp set sale_price = ?
                from catalog_products p where p.id = cp.product_id and cp.company_id = ? and p.reference = ?
                """, sale, company, reference);
        jdbc.update("""
                update catalog_company_variants cv set source_price = ?, source_stock = ?,
                    stock_reported_in_latest = ?
                from catalog_variants v join catalog_products p on p.id = v.product_id
                where cv.variant_id = v.id and cv.company_id = ? and p.reference = ?
                """, origin, stock, stock != null, company, reference);
    }

    @Test
    void paginatesGroupsSearchesAndFiltersWithoutAnyProviderCall() {
        var tenant = tenant();
        String token = tenant.user().token();

        assertThat(call(null, HttpMethod.GET, "/api/catalog", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        var empty = call(token, HttpMethod.GET, "/api/catalog", null);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(empty.getHeaders().getCacheControl()).contains("no-store");
        assertThat(empty.getBody().path("totalItems").asLong()).isZero();
        assertThat(empty.getBody().path("lastSync").isNull()).isTrue();

        createProduct(token, "MAN-1", "Caneca manual", new BigDecimal("25.50"), "Manuais");
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=MANUAL", null).getBody()
                .path("items").get(0).path("source").asText()).isEqualTo("MANUAL");
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=XBZ", null).getBody()
                .path("items").size()).isZero();

        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        var first = call(token, HttpMethod.GET, "/api/catalog?size=1&page=0", null).getBody();
        assertThat(first.path("totalItems").asLong()).isEqualTo(3);
        assertThat(first.path("size").asInt()).isEqualTo(1);
        assertThat(first.path("items").size()).isEqualTo(1);
        assertThat(first.path("items").get(0).path("reference").asText()).isEqualTo("BOLSA");

        var last = call(token, HttpMethod.GET, "/api/catalog?size=1&page=2", null).getBody();
        assertThat(last.path("items").get(0).path("reference").asText()).isEqualTo("MAN-1");

        var beyond = call(token, HttpMethod.GET, "/api/catalog?size=1&page=9", null).getBody();
        assertThat(beyond.path("items").size()).isZero();
        assertThat(beyond.path("totalItems").asLong()).isEqualTo(3);

        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=manual", null).getBody()
                .path("items").size()).isEqualTo(1);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=caNeCa", null).getBody()
                .path("items").size()).isEqualTo(2);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=001", null).getBody().path("items").get(0)
                .path("variants").get(0).has("externalCode")).isFalse();

        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=xbz", null).getBody()
                .path("totalItems").asLong()).isEqualTo(2);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=manual&q=CANECA", null).getBody()
                .path("totalItems").asLong()).isEqualTo(1);

        var sync = call(token, HttpMethod.GET, "/api/catalog", null).getBody().path("lastSync");
        assertThat(sync.path("productCount").asInt()).isEqualTo(2);
        assertThat(sync.path("completedAt").isNull()).isFalse();

        assertThat(call(token, HttpMethod.GET, "/api/catalog?size=101", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?page=-1", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=OUTRA", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?page=abc", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void filtersCatalogAndOrderSelectionByCompanyCategory() {
        var tenant = tenant();
        var other = tenant();
        fixture(tenant);
        fixture(other);

        simulator.body = """
                [
                  {"CodigoXbz":"101","CodigoAmigavel":"CAN-CER","Nome":"Caneca Cerâmica","WebTipo":"Canecas"},
                  {"CodigoXbz":"102","CodigoAmigavel":"CAN-INOX","Nome":"Caneca Inox","WebTipo":"Canecas"},
                  {"CodigoXbz":"103","CodigoAmigavel":"GAR-INOX","Nome":"Garrafa Inox","WebTipo":"Squeezes e Garrafas"}
                ]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sync(other).getStatusCode()).isEqualTo(HttpStatus.OK);

        var categories = call(tenant.user().token(), HttpMethod.GET, "/api/categories", null).getBody();
        long canecasId = categoryId(categories, "Canecas");
        long garrafasId = categoryId(categories, "Squeezes e Garrafas");

        createProduct(tenant.user().token(), "MAN-CER", "Caneca Artesanal", new BigDecimal("35.00"), canecasId);

        var byCategory = call(tenant.user().token(), HttpMethod.GET,
                "/api/catalog?categoryId=" + canecasId, null).getBody();
        assertThat(byCategory.path("totalItems").asLong()).isEqualTo(3);

        var orderModal = call(tenant.user().token(), HttpMethod.GET,
                "/api/catalog?orderSelection=true&categoryId=" + canecasId, null).getBody();
        assertThat(orderModal.path("totalItems").asLong()).isEqualTo(3);
        assertThat(orderModal.path("items").get(0).path("categoryName").asText()).isEqualTo("Canecas");

        var garrafasOnly = call(tenant.user().token(), HttpMethod.GET,
                "/api/catalog?categoryId=" + garrafasId, null).getBody();
        assertThat(garrafasOnly.path("totalItems").asLong()).isEqualTo(1);
        assertThat(garrafasOnly.path("items").get(0).path("reference").asText()).isEqualTo("GAR-INOX");

        var crossTenantFilter = call(other.user().token(), HttpMethod.GET,
                "/api/catalog?categoryId=" + canecasId, null).getBody();
        assertThat(crossTenantFilter.path("totalItems").asLong()).isZero();
    }

    @Test
    void filtersProductsBySupplierRespectingPaginationOtherFiltersAndCompanyIsolation() {
        var tenant = tenant();
        String token = tenant.user().token();
        long supplierA = seed(tenant.company(), "Fornecedor A", "MANUAL", true);
        long supplierB = seed(tenant.company(), "Fornecedor B", "MANUAL", true);
        long categoryA = category(token, "Categoria A");
        long categoryB = category(token, "Categoria B");

        createWithSupplier(token, "A-1", "Produto A1", supplierA, categoryA);
        createWithSupplier(token, "A-2", "Produto A2", supplierA, categoryA);
        createWithSupplier(token, "B-1", "Produto B1", supplierB, categoryB);

        var allA = call(token, HttpMethod.GET, "/api/catalog?supplierId=" + supplierA, null).getBody();
        assertThat(allA.path("totalItems").asLong()).isEqualTo(2);
        var referencesA = new java.util.ArrayList<String>();
        allA.path("items").forEach(item -> referencesA.add(item.path("reference").asText()));
        assertThat(referencesA).containsExactlyInAnyOrder("A-1", "A-2");

        var pagedA = call(token, HttpMethod.GET,
                "/api/catalog?supplierId=" + supplierA + "&size=1&page=1", null).getBody();
        assertThat(pagedA.path("totalItems").asLong()).isEqualTo(2);
        assertThat(pagedA.path("items").size()).isEqualTo(1);
        assertThat(pagedA.path("items").get(0).path("reference").asText()).isEqualTo("A-2");

        var combined = call(token, HttpMethod.GET,
                "/api/catalog?supplierId=" + supplierB + "&source=MANUAL&q=B1", null).getBody();
        assertThat(combined.path("totalItems").asLong()).isEqualTo(1);
        assertThat(combined.path("items").get(0).path("reference").asText()).isEqualTo("B-1");

        var byCategory = call(token, HttpMethod.GET,
                "/api/catalog?supplierId=" + supplierA + "&categoryId=" + categoryA, null).getBody();
        assertThat(byCategory.path("totalItems").asLong()).isEqualTo(2);
        assertThat(call(token, HttpMethod.GET,
                "/api/catalog?supplierId=" + supplierA + "&categoryId=" + categoryB, null).getBody()
                .path("totalItems").asLong()).isZero();

        var other = tenant();
        fixture(other);
        var foreign = call(other.user().token(), HttpMethod.GET,
                "/api/catalog?supplierId=" + supplierA, null).getBody();
        assertThat(foreign.path("totalItems").asLong()).isZero();
    }

    private long category(String token, String name) {
        var response = call(token, HttpMethod.POST, "/api/categories", java.util.Map.of("name", name));
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        return response.getBody().path("id").asLong();
    }

    private void createWithSupplier(String token, String reference, String name, long supplierId, long categoryId) {
        var response = call(token, HttpMethod.POST, "/api/products", java.util.Map.of(
                "reference", reference,
                "name", name,
                "description", "Descrição de " + name,
                "basePrice", new BigDecimal("10.00"),
                "supplierId", supplierId,
                "categoryId", categoryId));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    private static long categoryId(com.fasterxml.jackson.databind.JsonNode list, String name) {
        for (var item : list) {
            if (name.equals(item.path("name").asText())) {
                return item.path("id").asLong();
            }
        }
        throw new AssertionError("Categoria não encontrada: " + name);
    }
}
