package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderSnapshotIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void preservesOneSnapshotPerItemEvenWhenTheSameVariantRepeats() {
        var fixture = fixture();
        JsonNode product = createProduct(fixture, "SNAP-1", "Nome original", new BigDecimal("30.00"), "Geral");
        long variant = product.path("id").asLong();
        long category = product.path("categoryId").asLong();

        var created = order(fixture, variant, variant);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = created.getBody().path("id").asLong();
        assertThat(created.getBody().path("items").findValuesAsText("productReference"))
                .containsExactly("SNAP-1", "SNAP-1");
        assertThat(created.getBody().path("items").findValuesAsText("productName"))
                .containsExactly("Nome original", "Nome original");

        assertThat(call(fixture.token(), HttpMethod.PUT, "/api/products/" + variant, Map.of(
                "reference", "SNAP-2", "name", "Nome renomeado", "description", "Nova descrição",
                "basePrice", new BigDecimal("45.00"), "supplierId", manualSupplier(fixture.token()), "categoryId", category)).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        var reloaded = call(fixture.token(), HttpMethod.GET, "/api/orders/" + orderId, null).getBody();
        assertThat(reloaded.path("items").findValuesAsText("productReference"))
                .containsExactly("SNAP-1", "SNAP-1");
        assertThat(reloaded.path("items").findValuesAsText("productName"))
                .containsExactly("Nome original", "Nome original");

        var edited = call(fixture.token(), HttpMethod.PUT, "/api/orders/" + orderId, Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variant, "quantity", 1),
                        Map.of("productId", variant, "quantity", 2))));
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().path("items").findValuesAsText("productReference"))
                .containsExactly("SNAP-1", "SNAP-1");
        assertThat(edited.getBody().path("items").findValuesAsText("productName"))
                .containsExactly("Nome original", "Nome original");
        assertThat(edited.getBody().path("items").findValuesAsText("productId"))
                .containsExactly(String.valueOf(variant), String.valueOf(variant));

        var fresh = order(fixture, variant);
        assertThat(fresh.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(fresh.getBody().path("items").get(0).path("productReference").asText()).isEqualTo("SNAP-2");
        assertThat(fresh.getBody().path("items").get(0).path("productName").asText()).isEqualTo("Nome renomeado");

        var rows = jdbc.queryForList("""
                select id, product_reference, product_name from order_items
                where order_id = ? order by id
                """, orderId);
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("product_reference")).isEqualTo("SNAP-1");
            assertThat(row.get("product_name")).isEqualTo("Nome original");
        });
        assertThat(rows.stream().map(row -> row.get("id")).distinct()).hasSize(2);
        assertThat(jdbc.queryForObject(
                "select count(distinct catalog_variant_id) from order_items where order_id = ?",
                Long.class, orderId)).isEqualTo(1L);
    }

    private org.springframework.http.ResponseEntity<JsonNode> order(CatalogIntegrationSupport.Fixture fixture,
                                                                    long... variants) {
        List<Map<String, Object>> items = java.util.Arrays.stream(variants)
                .mapToObj(variant -> Map.<String, Object>of("productId", variant, "quantity", 1))
                .toList();
        return call(fixture.token(), HttpMethod.POST, "/api/orders",
                Map.of("customerId", fixture.customer(), "items", items));
    }
}
