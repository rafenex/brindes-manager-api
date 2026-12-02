package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogQueryIntegrationTest extends CatalogIntegrationSupport {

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

    private static long categoryId(com.fasterxml.jackson.databind.JsonNode list, String name) {
        for (var item : list) {
            if (name.equals(item.path("name").asText())) {
                return item.path("id").asLong();
            }
        }
        throw new AssertionError("Categoria não encontrada: " + name);
    }
}
