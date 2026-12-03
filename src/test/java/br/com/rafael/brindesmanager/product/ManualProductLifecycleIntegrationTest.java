package br.com.rafael.brindesmanager.product;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ManualProductLifecycleIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void createsEditsDeactivatesAndNeverWritesLegacyTables() {
        var fixture = fixture();
        JsonNode created = createProduct(fixture, "LIFE-1", "Produto manual", new BigDecimal("12.00"), "Ciclo");
        long variant = created.path("id").asLong();
        long category = created.path("categoryId").asLong();

        var edited = call(fixture.token(), HttpMethod.PUT, "/api/products/" + variant, Map.of(
                "reference", "LIFE-1B", "name", "Produto editado", "description", "Editado",
                "supplierId", manualSupplier(fixture.token()), "basePrice", new BigDecimal("18.50"), "categoryId", category));
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().path("reference").asText()).isEqualTo("LIFE-1B");
        assertThat(edited.getBody().path("name").asText()).isEqualTo("Produto editado");
        assertThat(edited.getBody().path("basePrice").decimalValue()).isEqualByComparingTo("18.50");
        assertThat(edited.getBody().path("id").asLong()).isEqualTo(variant);

        createProduct(fixture.token(), "LIFE-2", "Outro produto", new BigDecimal("3.00"), category);
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/products", Map.of(
                "reference", "life-1b", "name", "Conflito", "supplierId", manualSupplier(fixture.token()), "basePrice", 1, "newCategoryName", "Ciclo"))
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(call(fixture.token(), HttpMethod.PUT, "/api/products/" + variant, Map.of(
                "reference", "LIFE-2", "name", "Conflito", "supplierId", manualSupplier(fixture.token()), "basePrice", 1, "categoryId", category))
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(call(fixture.token(), HttpMethod.DELETE, "/api/products/" + variant, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(fixture.token(), HttpMethod.GET, "/api/products/" + variant, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(fixture.token(), HttpMethod.GET, "/api/products", null).getBody()
                .findValuesAsText("reference")).containsExactly("LIFE-2");
        assertThat(call(fixture.token(), HttpMethod.GET, "/api/products/dropdown", null).getBody()
                .toString()).contains("LIFE-2").contains("\"reference\":\"LIFE-1B\"")
                .contains("\"active\":false");
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", java.util.List.of(Map.of("productId", variant, "quantity", 1))))
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        var catalog = call(fixture.token(), HttpMethod.GET, "/api/catalog?source=MANUAL&q=LIFE-1B", null).getBody();
        assertThat(catalog.path("items").get(0).path("active").asBoolean()).isFalse();
        assertThat(catalog.path("items").get(0).path("variants").get(0).path("active").asBoolean()).isFalse();

        assertThat(jdbc.queryForObject("select count(*) from products where company_id = ?",
                Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from xbz_company_variant where company_id = ?",
                Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from xbz_catalog_sync where company_id = ?",
                Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from xbz_catalog_product where codigo_amigavel in ('LIFE-1','LIFE-1B','LIFE-2')",
                Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from xbz_catalog_variant where codigo_amigavel in ('LIFE-1','LIFE-1B','LIFE-2')",
                Long.class)).isZero();
    }
}
