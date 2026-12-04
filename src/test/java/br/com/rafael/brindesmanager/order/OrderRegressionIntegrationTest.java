package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import br.com.rafael.brindesmanager.enums.OrderStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderRegressionIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void keepsEveryStatusNullablePricesAndPdfSnapshotBehavior() {
        var fixture = fixture();
        long variant = createProduct(fixture, "REG-1", "Produto de regressão", new BigDecimal("10.00"), "Geral")
                .path("id").asLong();

        var created = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variant, "quantity", 2, "unitPrice", new BigDecimal("12.50")))));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().path("totalAmount").decimalValue()).isEqualByComparingTo("25.00");
        long orderId = created.getBody().path("id").asLong();

        for (OrderStatus status : OrderStatus.values()) {
            var updated = call(fixture.token(), HttpMethod.PATCH, "/api/orders/" + orderId + "/status",
                    Map.of("status", status.name()));
            assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(updated.getBody().path("status").asText()).isEqualTo(status.name());
        }

        var nullable = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variant, "quantity", 3))));
        assertThat(nullable.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(nullable.getBody().path("totalAmount").isNull()).isTrue();
        assertThat(nullable.getBody().path("items").get(0).path("unitPrice").isNull()).isTrue();
        assertThat(nullable.getBody().path("items").get(0).path("totalPrice").isNull()).isTrue();
        assertThat(nullable.getBody().path("items").get(0).path("productReference").asText())
                .isEqualTo("REG-1");
        assertThat(nullable.getBody().path("items").get(0).path("productName").asText())
                .isEqualTo("Produto de regressão");

        var repeated = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variant, "quantity", 1, "unitPrice", 5),
                        Map.of("productId", variant, "quantity", 2, "unitPrice", 7))));
        assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(repeated.getBody().path("items").findValuesAsText("productId"))
                .containsExactly(String.valueOf(variant), String.valueOf(variant));
        assertThat(repeated.getBody().path("totalAmount").decimalValue()).isEqualByComparingTo("19.00");

        var pdf = pdf(fixture.token(), orderId);
        assertThat(pdf.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pdf.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(new String(pdf.getBody(), 0, 4)).isEqualTo("%PDF");
        assertThat(pdf.getBody().length).isGreaterThan(500);

        assertThat(call(fixture.token(), HttpMethod.DELETE, "/api/products/" + variant, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variant, "quantity", 1)))).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(fixture.token(), HttpMethod.GET, "/api/orders/" + orderId, null).getBody()
                .path("items").get(0).path("productReference").asText()).isEqualTo("REG-1");
    }

    private ResponseEntity<byte[]> pdf(String token, long orderId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return http.exchange("/api/orders/" + orderId + "/pdf", HttpMethod.GET, new HttpEntity<>(headers),
                byte[].class);
    }
}
