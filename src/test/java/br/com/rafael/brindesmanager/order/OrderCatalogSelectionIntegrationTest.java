package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCatalogSelectionIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void selectsSupplierVariantsAndPricesAnIntegratedGroupOnlyOnce() {
        var tenant = tenant();
        var owner = fixture(tenant);
        var outsider = fixture();
        simulator.body = """
                [{"CodigoAmigavel":"PED-GROUP","CodigoXbz":"PED-1","CodigoComposto":"PED-1-REF","Nome":"PED-1","PrecoVenda":80,"QuantidadeDisponivel":0},
                 {"CodigoAmigavel":"PED-GROUP","CodigoXbz":"PED-2","CodigoComposto":"PED-2-REF","Nome":"PED-2","PrecoVenda":40},
                 {"CodigoAmigavel":"PED-GROUP","CodigoXbz":"PED-3","CodigoComposto":"PED-3-REF","Nome":"PED-3"}]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        String filter = "/api/catalog?orderSelection=true&q=PED-GROUP&size=1&supplierId=" + tenant.supplier();
        var result = call(owner.token(), HttpMethod.GET, filter, null);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getBody().path("totalItems").asLong()).isEqualTo(1);
        assertThat(call(owner.token(), HttpMethod.GET, filter + "&page=1", null)
                .getBody().path("items").isEmpty()).isTrue();
        assertThat(call(outsider.token(), HttpMethod.GET, filter, null)
                .getBody().path("totalItems").asLong()).isZero();

        JsonNode group = result.getBody().path("items").get(0);
        JsonNode selected = variant(group, "PED-1-REF");
        assertThat(selected.path("stockQuantity").asLong(-1)).isZero();
        long first = selected.path("id").asLong();
        long noSource = variant(group, "PED-3-REF").path("id").asLong();
        String pricing = "/api/catalog/" + group.path("id").asLong() + "/pricing";
        assertThat(call(outsider.token(), HttpMethod.POST, "/api/orders", request(outsider, first, 100))
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        var belowOrigin = call(owner.token(), HttpMethod.POST, "/api/orders", request(owner, first, 50));
        assertThat(belowOrigin.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(call(owner.token(), HttpMethod.POST, "/api/orders", request(owner, noSource, 25))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(call(owner.token(), HttpMethod.GET, pricing, null).getBody().path("markupPercent").isNull()).isTrue();

        String order = "/api/orders/" + belowOrigin.getBody().path("id").asLong();
        var rollback = Map.of("customerId", owner.customer(), "items", List.of(
                Map.of("productId", first, "quantity", 1, "unitPrice", 100),
                Map.of("productId", Long.MAX_VALUE, "quantity", 1)));
        assertThat(call(owner.token(), HttpMethod.PUT, order, rollback).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(owner.token(), HttpMethod.GET, pricing, null).getBody().path("markupPercent").isNull()).isTrue();

        var initialized = call(owner.token(), HttpMethod.PUT, order, request(owner, first, 100));
        assertThat(initialized.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(initialized.getBody().path("items").get(0).path("productId").asLong()).isEqualTo(first);
        var prices = call(owner.token(), HttpMethod.GET, pricing, null).getBody();
        assertThat(prices.path("markupPercent").decimalValue()).isEqualByComparingTo("25");
        assertThat(variant(prices, "PED-1-REF").path("salePrice").decimalValue()).isEqualByComparingTo("100");
        assertThat(variant(prices, "PED-2-REF").path("salePrice").decimalValue()).isEqualByComparingTo("100");
        assertThat(variant(prices, "PED-3-REF").path("salePrice").decimalValue()).isEqualByComparingTo("100");

        var edited = call(owner.token(), HttpMethod.PUT, order, request(owner, first, 125));
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().path("items").get(0).path("unitPrice").decimalValue())
                .isEqualByComparingTo("125");
        assertThat(call(owner.token(), HttpMethod.GET, pricing, null).getBody()).isEqualTo(prices);

        var large = new BigDecimal("10000000000.25");
        var largeOrder = call(owner.token(), HttpMethod.PUT, order, request(owner, first, large));
        assertThat(largeOrder.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(owner.token(), HttpMethod.GET, order, null).getBody().path("totalAmount").decimalValue())
                .isEqualByComparingTo(large);
        assertThat(variant(call(owner.token(), HttpMethod.GET, filter, null).getBody().path("items").get(0),
                "PED-1-REF").path("stockQuantity").asLong(-1)).isZero();
    }

    @Test
    void usesTheCommercialReferenceInCatalogOrdersAndPdf() throws Exception {
        var tenant = tenant();
        var owner = fixture(tenant);
        simulator.body = """
                [{"CodigoXbz":"X231215","CodigoAmigavel":"19049","CodigoComposto":"19049-BCO/INO","Nome":"ABRIDOR DE GARRAFA AÇO","CorWebPrincipal":"BRANCO","CorWebSecundaria":"INOX"},
                 {"CodigoXbz":"X231223","CodigoAmigavel":"19049","CodigoComposto":"19049-PRE/INO","Nome":"ABRIDOR DE GARRAFA AÇO","CorWebPrincipal":"PRETO","CorWebSecundaria":"INOX"}]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        var catalog = call(owner.token(), HttpMethod.GET, "/api/catalog?orderSelection=true&q=19049", null);
        assertThat(catalog.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(catalog.getBody().path("totalItems").asLong()).isEqualTo(1);
        assertThat(call(owner.token(), HttpMethod.GET, "/api/catalog?q=BCO/INO", null)
                .getBody().path("totalItems").asLong()).isEqualTo(1);
        JsonNode group = catalog.getBody().path("items").get(0);
        assertThat(group.path("reference").asText()).isEqualTo("19049");
        JsonNode selected = variant(group, "19049-BCO/INO");
        assertThat(selected.has("externalCode")).isFalse();
        assertThat(selected.path("reference").asText()).isEqualTo("19049-BCO/INO");
        long variantId = selected.path("id").asLong();
        long blackId = variant(group, "19049-PRE/INO").path("id").asLong();
        var created = call(owner.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", owner.customer(), "items", List.of(
                        Map.of("productId", variantId, "quantity", 1, "unitPrice", 12),
                        Map.of("productId", blackId, "quantity", 1, "unitPrice", 13))));
        assertThat(created.getBody().path("items").findValuesAsText("productName"))
                .containsExactlyInAnyOrder("ABRIDOR DE GARRAFA AÇO",
                        "ABRIDOR DE GARRAFA AÇO");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = created.getBody().path("id").asLong();
        assertThat(pdfText(owner, "/api/orders/" + orderId).replaceAll("\\s+", " "))
                .contains("19049-PRE/INO", "ABRIDOR DE GARRAFA AÇO")
                .doesNotContain("X231223", "PRETO / INOX");
        assertThat(created.getBody().path("items").get(0).path("productReference").asText())
                .isEqualTo("19049-BCO/INO");
        assertThat(storedReference(orderId, variantId)).isEqualTo("19049-BCO/INO");
        assertThat(created.getBody().path("items").get(0).path("productName").asText())
                .isEqualTo("ABRIDOR DE GARRAFA AÇO");

        simulator.body = simulator.body.replace("19049-BCO/INO", "19049-BRANCO");
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        String order = "/api/orders/" + orderId;
        var updated = call(owner.token(), HttpMethod.PUT, order, request(owner, variantId, 13));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().path("items").get(0).path("productReference").asText())
                .isEqualTo("19049-BCO/INO");
        assertThat(pdfText(owner, order).replaceAll("\\s+", " "))
                .contains("19049-BCO/INO", "ABRIDOR DE GARRAFA AÇO")
                .doesNotContain("X231215", "BRANCO / INOX");
    }

    private String storedReference(long orderId, long variantId) {
        return jdbc.queryForObject("""
                select product_reference from order_items where order_id = ? and catalog_variant_id = ?
                """, String.class, orderId, variantId);
    }

    private String pdfText(Fixture owner, String path) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        var pdf = http.exchange(path + "/pdf", HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertThat(pdf.getStatusCode()).isEqualTo(HttpStatus.OK);
        var reader = new PdfReader(pdf.getBody());
        try {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }

    @Test
    void initializesAnUnpricedManualProductAndPreservesTheFirstCatalogPrice() {
        var owner = fixture();
        long id = createProduct(owner, "CAN-017", "Caneca", BigDecimal.TEN, "Canecas").path("id").asLong();
        jdbc.update("""
                update catalog_company_products set sale_price = null where company_id = ? and product_id = (select product_id from catalog_variants where id = ?)
                """, owner.company(), id);
        assertThat(call(owner.token(), HttpMethod.POST, "/api/orders", request(owner, id, 12))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(call(owner.token(), HttpMethod.POST, "/api/orders", request(owner, id, 20))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(jdbc.queryForObject("""
                select sale_price from catalog_company_products where company_id = ? and product_id = (select product_id from catalog_variants where id = ?)
                """, BigDecimal.class, owner.company(), id)).isEqualByComparingTo("12");
    }

    private Map<String, Object> request(Fixture owner, long variantId, Number price) {
        return Map.of("customerId", owner.customer(),
                "items", List.of(Map.of("productId", variantId, "quantity", 1, "unitPrice", price)));
    }

    private JsonNode variant(JsonNode group, String code) {
        for (JsonNode variant : group.path("variants")) {
            if (code.equals(variant.path("reference").asText())) return variant;
        }
        throw new AssertionError("Variação ausente: " + code);
    }
}
