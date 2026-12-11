package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogIsolationIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void neverExposesGroupsOrCommercialDataFromAnotherCompany() {
        var first = tenant();
        var second = tenant();
        fixture(first);
        fixture(second);
        var firstProduct = createProduct(first.user().token(), "ISO-1", "Produto da primeira", new BigDecimal("11.00"),
                "Categoria 1");
        long firstVariant = firstProduct.path("id").asLong();
        createProduct(second.user().token(), "ISO-2", "Produto da segunda", new BigDecimal("22.00"), "Categoria 2");

        simulator.body = """
                [{"CodigoXbz":"A1","CodigoAmigavel":"GRUPO-A","Nome":"Grupo A","PrecoVenda":5.00,"QuantidadeDisponivel":7}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        simulator.body = """
                [{"CodigoXbz":"B1","CodigoAmigavel":"GRUPO-B","Nome":"Grupo B","PrecoVenda":9.00,"QuantidadeDisponivel":9}]
                """;
        assertThat(sync(second).getStatusCode()).isEqualTo(HttpStatus.OK);

        var firstCatalog = call(first.user().token(), HttpMethod.GET, "/api/catalog?size=100", null).getBody();
        assertThat(firstCatalog.path("items").toString())
                .contains("ISO-1", "GRUPO-A")
                .doesNotContain("ISO-2", "GRUPO-B");
        assertThat(item(firstCatalog, "GRUPO-A").path("variants").get(0).path("sourcePrice").decimalValue())
                .isEqualByComparingTo("5.0");
        assertThat(item(firstCatalog, "ISO-1").path("variants").get(0).path("salePrice").decimalValue())
                .isEqualByComparingTo("11.0");

        var secondCatalog = call(second.user().token(), HttpMethod.GET, "/api/catalog?size=100", null).getBody();
        assertThat(secondCatalog.path("items").toString())
                .contains("ISO-2", "GRUPO-B")
                .doesNotContain("ISO-1", "GRUPO-A");
        assertThat(item(secondCatalog, "ISO-2").path("variants").get(0).path("salePrice").decimalValue())
                .isEqualByComparingTo("22.0");
        assertThat(item(secondCatalog, "GRUPO-B").path("variants").get(0).path("sourcePrice").decimalValue())
                .isEqualByComparingTo("9.0");

        assertThat(call(second.user().token(), HttpMethod.GET, "/api/catalog?q=ISO-1", null).getBody()
                .path("items").size()).isZero();
        assertThat(call(second.user().token(), HttpMethod.GET, "/api/catalog?q=A1", null).getBody()
                .path("items").size()).isZero();
        assertThat(call(second.user().token(), HttpMethod.GET, "/api/catalog?source=XBZ", null).getBody()
                .path("items").get(0).path("reference").asText()).isEqualTo("GRUPO-B");

        assertThat(call(second.user().token(), HttpMethod.GET, "/api/products/" + firstVariant, null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(second.user().token(), HttpMethod.PUT, "/api/products/" + firstVariant, Map.of(
                "reference", "INVADIDO", "name", "Invasão", "basePrice", 1, "categoryId", 1, "supplierId", manualSupplier(second.user().token())))
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(second.user().token(), HttpMethod.GET, "/api/products/dropdown", null).getBody()
                .toString()).contains("ISO-2").doesNotContain("ISO-1");

        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and v.reference = 'ISO-1'
                """, Long.class, second.company())).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                where cp.company_id = ? and p.owner_company_id = ?
                """, Long.class, second.company(), first.company())).isZero();
        assertThat(jdbc.queryForObject("""
                select cp.sale_price from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                join catalog_company_products cp on cp.product_id = v.product_id and cp.company_id = cv.company_id
                where cv.company_id = ? and v.reference = 'ISO-2'
                """, BigDecimal.class, second.company())).isEqualByComparingTo("22.0");
    }

    private JsonNode item(JsonNode catalog, String reference) {
        for (JsonNode item : catalog.path("items")) {
            if (reference.equals(item.path("reference").asText())) {
                return item;
            }
        }
        throw new AssertionError("Grupo não encontrado: " + reference);
    }

    @Test
    void onlyAdministratorsCanManageProductsDirectly() {
        var owner = register();
        long product = createProduct(owner.token(), "ADMIN-ONLY", "Produto", BigDecimal.ONE, "Geral")
                .path("id").asLong();
        fixture(owner);
        var regular = asRegularUser(owner);
        String route = "/api/products/" + product;

        assertThat(call(regular.token(), HttpMethod.GET, "/api/catalog", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(regular.token(), HttpMethod.GET, "/api/products/dropdown", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(regular.token(), HttpMethod.POST, "/api/products", Map.of()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(regular.token(), HttpMethod.PUT, route, Map.of()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(regular.token(), HttpMethod.DELETE, route, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }
}
