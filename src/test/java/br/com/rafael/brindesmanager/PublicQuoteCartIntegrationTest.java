package br.com.rafael.brindesmanager;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PublicQuoteCartIntegrationTest extends XbzCatalogTestFixtures {

    private ResponseEntity<JsonNode> publicPost(String path, String domain, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (domain != null) {
            headers.set("X-Catalog-Domain", domain);
        }
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    void submitsPublicQuoteCartIsolatesByCompanyAndConvertsToDefinitiveOrder() {
        var adminDvr = register();
        long companyDvr = company(adminDvr);
        trackCatalogCompany(companyDvr);

        var adminEmp2 = register();
        long companyEmp2 = company(adminEmp2);
        trackCatalogCompany(companyEmp2);

        jdbc.update("update companies set name = 'DVR Brindes', public_domain = 'dvr-cart.localhost' where id = ?", companyDvr);
        jdbc.update("update companies set name = 'Alfa Brindes', public_domain = 'alfa-cart.localhost' where id = ?", companyEmp2);

        long supDvr = call(adminDvr, HttpMethod.POST, PATH, Map.of("name", "Fornecedor DVR Cart"), JsonNode.class).getBody().path("id").asLong();
        long catDvr = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas Cart"), JsonNode.class).getBody().path("id").asLong();

        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Precificada DVR", "reference", "CART-DVR-01", "basePrice", 12.50,
                "categoryId", catDvr, "supplierId", supDvr
        ), JsonNode.class);
        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Sob Consulta DVR", "reference", "CART-DVR-02", "basePrice", 10.00,
                "categoryId", catDvr, "supplierId", supDvr
        ), JsonNode.class);
        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Produto Nao Publicado DVR", "reference", "CART-DVR-03", "basePrice", 10.00,
                "categoryId", catDvr, "supplierId", supDvr
        ), JsonNode.class);

        long supEmp2 = call(adminEmp2, HttpMethod.POST, PATH, Map.of("name", "Fornecedor Alfa Cart"), JsonNode.class).getBody().path("id").asLong();
        long catEmp2 = call(adminEmp2, HttpMethod.POST, "/api/categories", Map.of("name", "Garrafas Cart"), JsonNode.class).getBody().path("id").asLong();
        call(adminEmp2, HttpMethod.POST, "/api/products", Map.of(
                "name", "Garrafa Alfa", "reference", "CART-ALFA-01", "basePrice", 30.00,
                "categoryId", catEmp2, "supplierId", supEmp2
        ), JsonNode.class);

        try {
            long prodPriced = call(adminDvr, HttpMethod.GET, "/api/catalog?q=CART-DVR-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodConsult = call(adminDvr, HttpMethod.GET, "/api/catalog?q=CART-DVR-02", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodUnpublished = call(adminDvr, HttpMethod.GET, "/api/catalog?q=CART-DVR-03", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodAlfa = call(adminEmp2, HttpMethod.GET, "/api/catalog?q=CART-ALFA-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();

            // Publish priced + consultative on DVR, publish Alfa on Emp2
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodPriced + "/site-proprio/publicar",
                    Map.of("updatePrice", true, "salePrice", 12.50), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodConsult + "/site-proprio/publicar",
                    new java.util.HashMap<String, Object>() {{ put("updatePrice", true); put("salePrice", null); }},
                    JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(call(adminEmp2, HttpMethod.POST, "/api/catalog/" + prodAlfa + "/site-proprio/publicar",
                    Map.of("updatePrice", true, "salePrice", 30.00), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

            // Reject unknown domain, unpublished product, and cross-company product
            assertThat(publicPost("/api/public/catalog/quotes", "desconhecido.localhost", Map.of(
                    "customerName", "Maria", "customerEmail", "maria@cliente.com", "customerPhone", "11999990000",
                    "items", List.of(Map.of("productId", prodPriced, "quantity", 10))
            )).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            assertThat(publicPost("/api/public/catalog/quotes", "dvr-cart.localhost", Map.of(
                    "customerName", "Maria", "customerEmail", "maria@cliente.com", "customerPhone", "11999990000",
                    "items", List.of(Map.of("productId", prodUnpublished, "quantity", 10))
            )).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            assertThat(publicPost("/api/public/catalog/quotes", "dvr-cart.localhost", Map.of(
                    "customerName", "Maria", "customerEmail", "maria@cliente.com", "customerPhone", "11999990000",
                    "items", List.of(Map.of("productId", prodAlfa, "quantity", 10))
            )).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

            // Submit valid multi-item quote cart on DVR (20x priced at 12.50 = 250.00 + 50x consultative)
            var submitted = publicPost("/api/public/catalog/quotes", "WWW.DVR-CART.LOCALHOST:4201", Map.of(
                    "customerName", "Maria Silva",
                    "customerEmail", "maria.silva@cliente.com",
                    "customerPhone", "(11) 98888-7777",
                    "customerCompany", "Empresa Cliente Ltda",
                    "notes", "Preciso para evento dia 20",
                    "items", List.of(
                            Map.of("productId", prodPriced, "quantity", 20),
                            Map.of("productId", prodConsult, "quantity", 50)
                    )
            ));
            assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long quoteId = submitted.getBody().path("quoteId").asLong();
            assertThat(quoteId).isPositive();
            assertThat(submitted.getBody().path("protocol").asText()).isEqualTo("ORC-" + quoteId);
            assertThat(submitted.getBody().path("itemsCount").asInt()).isEqualTo(2);
            assertThat(submitted.getBody().path("estimatedTotal").decimalValue()).isEqualByComparingTo("250.00");
            assertThat(submitted.getBody().path("hasConsultativeItems").asBoolean()).isTrue();

            // DVR admin sees the quote with origin = SITE_PROPRIO
            var dvrQuotes = call(adminDvr, HttpMethod.GET, "/api/quotes", null, JsonNode.class);
            assertThat(dvrQuotes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(dvrQuotes.getBody()).hasSize(1);
            assertThat(dvrQuotes.getBody().get(0).path("id").asLong()).isEqualTo(quoteId);
            assertThat(dvrQuotes.getBody().get(0).path("origin").asText()).isEqualTo("SITE_PROPRIO");
            assertThat(dvrQuotes.getBody().get(0).path("unread").asBoolean()).isTrue();

            // Empresa 2 cannot see or access DVR's quote
            var emp2Quotes = call(adminEmp2, HttpMethod.GET, "/api/quotes", null, JsonNode.class);
            assertThat(emp2Quotes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(emp2Quotes.getBody()).isEmpty();
            assertThat(call(adminEmp2, HttpMethod.GET, "/api/quotes/" + quoteId, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            // DVR admin converts SITE_PROPRIO quote into definitive internal order/quote
            var createdOrder = call(adminDvr, HttpMethod.POST, "/api/quotes/" + quoteId + "/create-order", null, JsonNode.class);
            assertThat(createdOrder.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(createdOrder.getBody().path("items")).hasSize(2);
            assertThat(createdOrder.getBody().path("origin").asText()).isEqualTo("SITE_PROPRIO");
            long orderId = createdOrder.getBody().path("id").asLong();

            // Order detail preserves SITE_PROPRIO origin, customer message, and original request text
            var fetchedOrder = call(adminDvr, HttpMethod.GET, "/api/orders/" + orderId, null, JsonNode.class);
            assertThat(fetchedOrder.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(fetchedOrder.getBody().path("origin").asText()).isEqualTo("SITE_PROPRIO");
            assertThat(fetchedOrder.getBody().path("customerMessage").asText()).isEqualTo("Preciso para evento dia 20");

            var originalRes = call(adminDvr, HttpMethod.GET, "/api/orders/imports/original/" + orderId, null, JsonNode.class);
            assertThat(originalRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(originalRes.getBody().path("original").asText()).contains("Origem: Site próprio");
        } finally {
            jdbc.update("update companies set public_domain = null where id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from notifications where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from store_quotes where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from order_items where order_id in (select id from customer_orders where company_id in (?, ?))", companyDvr, companyEmp2);
            jdbc.update("delete from customer_orders where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from customers where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from categories where company_id in (?, ?)", companyDvr, companyEmp2);
        }
    }
}
