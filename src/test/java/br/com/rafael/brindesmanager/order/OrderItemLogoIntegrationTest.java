package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderItemLogoIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void persistsRestoresEditsLogoPersonalizationAndPreservesCatalogPhotoForOtherOrders() {
        var fixture = fixture();
        JsonNode product = createProduct(fixture, "PEN-AZ-01", "Caneta Azul", new BigDecimal("5.50"), "Canetas");
        long variantId = product.path("id").asLong();

        // Register a catalog photo on the variant
        String catalogPhotoUrl = "https://cdn.example.test/catalog/caneta-azul.png";
        jdbc.update("update catalog_variants set image_url = ? where id = ?", catalogPhotoUrl, variantId);

        String logoUrl = "https://r2.example.test/companies/logo-original.png";
        String composedUrl = "https://r2.example.test/companies/caneta-azul-com-logo.png";

        Map<String, Object> itemWithLogo = new LinkedHashMap<>();
        itemWithLogo.put("productId", variantId);
        itemWithLogo.put("quantity", 100);
        itemWithLogo.put("unitPrice", new BigDecimal("5.50"));
        itemWithLogo.put("customDescription", "Gravação laser 1 lado");
        itemWithLogo.put("composedImageUrl", composedUrl);
        itemWithLogo.put("logoImageUrl", logoUrl);
        itemWithLogo.put("logoPosX", 0.48);
        itemWithLogo.put("logoPosY", 0.52);
        itemWithLogo.put("logoScale", 0.30);
        itemWithLogo.put("logoRotation", 12.5);
        itemWithLogo.put("logoRemoveWhiteBg", true);

        // 1. Create quote 1 with logo personalization
        var created = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "notes", "Orçamento com logo",
                "items", List.of(itemWithLogo)
        ));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long order1Id = created.getBody().path("id").asLong();

        // 2. Reopen quote 1 and verify full logo state is restored alongside original catalog photo
        var reopened = call(fixture.token(), HttpMethod.GET, "/api/orders/" + order1Id, null);
        assertThat(reopened.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode reopenedItem = reopened.getBody().path("items").get(0);
        assertThat(reopenedItem.path("variantImageUrl").asText()).isEqualTo(catalogPhotoUrl);
        assertThat(reopenedItem.path("composedImageUrl").asText()).isEqualTo(composedUrl);
        assertThat(reopenedItem.path("logoImageUrl").asText()).isEqualTo(logoUrl);
        assertThat(reopenedItem.path("logoPosX").asDouble()).isEqualTo(0.48);
        assertThat(reopenedItem.path("logoPosY").asDouble()).isEqualTo(0.52);
        assertThat(reopenedItem.path("logoScale").asDouble()).isEqualTo(0.30);
        assertThat(reopenedItem.path("logoRotation").asDouble()).isEqualTo(12.5);
        assertThat(reopenedItem.path("logoRemoveWhiteBg").asBoolean()).isTrue();

        // 3. Edit logo personalization on quote 1 (undo white bg removal, adjust rotation & composed image)
        String updatedComposedUrl = "https://r2.example.test/companies/caneta-azul-com-logo-v2.png";
        Map<String, Object> editedItem = new LinkedHashMap<>(itemWithLogo);
        editedItem.put("composedImageUrl", updatedComposedUrl);
        editedItem.put("logoRotation", -15.0);
        editedItem.put("logoRemoveWhiteBg", false);

        var updated = call(fixture.token(), HttpMethod.PUT, "/api/orders/" + order1Id, Map.of(
                "customerId", fixture.customer(),
                "notes", "Orçamento atualizado",
                "items", List.of(editedItem)
        ));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode updatedItem = updated.getBody().path("items").get(0);
        assertThat(updatedItem.path("composedImageUrl").asText()).isEqualTo(updatedComposedUrl);
        assertThat(updatedItem.path("logoImageUrl").asText()).isEqualTo(logoUrl);
        assertThat(updatedItem.path("logoRotation").asDouble()).isEqualTo(-15.0);
        assertThat(updatedItem.path("logoRemoveWhiteBg").asBoolean()).isFalse();

        // 4. Create quote 2 for the exact same product WITHOUT logo and confirm catalog photo is untouched
        var createdOrder2 = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variantId, "quantity", 50))
        ));
        assertThat(createdOrder2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode order2Item = createdOrder2.getBody().path("items").get(0);
        assertThat(order2Item.path("variantImageUrl").asText()).isEqualTo(catalogPhotoUrl);
        assertThat(order2Item.path("composedImageUrl").isNull()).isTrue();
        assertThat(order2Item.path("logoImageUrl").isNull()).isTrue();
        assertThat(order2Item.path("logoRemoveWhiteBg").asBoolean()).isFalse();

        String storedCatalogPhoto = jdbc.queryForObject(
                "select image_url from catalog_variants where id = ?",
                String.class, variantId);
        assertThat(storedCatalogPhoto).isEqualTo(catalogPhotoUrl);
    }
}
