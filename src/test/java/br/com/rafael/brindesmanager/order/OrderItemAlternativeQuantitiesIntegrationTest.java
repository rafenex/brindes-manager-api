package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderItemAlternativeQuantitiesIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void persistsReopensValidatesApprovalAndGeneratesPdfForAlternativeQuantitiesWith039Logo() throws Exception {
        var fixture = fixture();
        JsonNode product = createProduct(fixture, "PEN-ALT-040", "Caneta Azul", new BigDecimal("5.50"), "Canetas");
        long variantId = product.path("id").asLong();

        String logoUrl = "https://r2.example.test/companies/logo-orig.png";
        String composedUrl = "https://r2.example.test/companies/caneta-azul-logo.png";

        Map<String, Object> itemWithOptions = new LinkedHashMap<>();
        itemWithOptions.put("productId", variantId);
        itemWithOptions.put("quantity", 100);
        itemWithOptions.put("customDescription", "Gravação laser");
        itemWithOptions.put("composedImageUrl", composedUrl);
        itemWithOptions.put("logoImageUrl", logoUrl);
        itemWithOptions.put("logoPosX", 0.5);
        itemWithOptions.put("logoPosY", 0.5);
        itemWithOptions.put("logoScale", 0.35);
        itemWithOptions.put("logoRotation", 0.0);
        itemWithOptions.put("logoRemoveWhiteBg", true);
        itemWithOptions.put("quantityOptions", List.of(
                Map.of("quantity", 100, "unitPrice", new BigDecimal("6.00"), "selected", false),
                Map.of("quantity", 300, "unitPrice", new BigDecimal("5.20"), "selected", false),
                Map.of("quantity", 500, "unitPrice", new BigDecimal("4.50"), "selected", false)
        ));

        // 1. Create quote with 3 alternative quantities and none selected -> totalAmount must be null (never summed)
        var created = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "notes", "Orçamento com faixas de volume",
                "items", List.of(itemWithOptions)
        ));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = created.getBody().path("id").asLong();
        assertThat(created.getBody().path("totalAmount").isNull()).isTrue();

        // 2. Reopen quote -> all 3 options + 039 logo fields restored
        var reopened = call(fixture.token(), HttpMethod.GET, "/api/orders/" + orderId, null);
        assertThat(reopened.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reopened.getBody().path("totalAmount").isNull()).isTrue();
        JsonNode itemNode = reopened.getBody().path("items").get(0);
        assertThat(itemNode.path("composedImageUrl").asText()).isEqualTo(composedUrl);
        assertThat(itemNode.path("logoImageUrl").asText()).isEqualTo(logoUrl);
        assertThat(itemNode.path("logoRemoveWhiteBg").asBoolean()).isTrue();
        JsonNode options = itemNode.path("quantityOptions");
        assertThat(options).hasSize(3);
        assertThat(options.get(0).path("quantity").asInt()).isEqualTo(100);
        assertThat(options.get(0).path("totalPrice").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(options.get(1).path("quantity").asInt()).isEqualTo(300);
        assertThat(options.get(1).path("totalPrice").decimalValue()).isEqualByComparingTo("1560.00");
        assertThat(options.get(2).path("quantity").asInt()).isEqualTo(500);
        assertThat(options.get(2).path("totalPrice").decimalValue()).isEqualByComparingTo("2250.00");

        // 3. Reject duplicate alternative quantities
        Map<String, Object> dupItem = new LinkedHashMap<>(itemWithOptions);
        dupItem.put("quantityOptions", List.of(
                Map.of("quantity", 100, "unitPrice", new BigDecimal("6.00")),
                Map.of("quantity", 100, "unitPrice", new BigDecimal("5.50"))
        ));
        var dupResponse = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(dupItem)
        ));
        assertThat(dupResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 4. Reject approval while no option is selected
        var blockedApproval = call(fixture.token(), HttpMethod.PATCH, "/api/orders/" + orderId + "/status",
                Map.of("status", "APPROVED"));
        assertThat(blockedApproval.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 5. PDF in BUDGET status shows all 3 options with blank overall Total
        String budgetPdfText = pdfText(fixture, "/api/orders/" + orderId).replaceAll("\\s+", " ");
        assertThat(budgetPdfText).contains("100", "600,00", "300", "1.560,00", "500", "2.250,00")
                .doesNotContain("4.410,00");

        // 6. Select option 300 and save -> totalAmount = 1560.00, history preserved
        Map<String, Object> chosenItem = new LinkedHashMap<>(itemWithOptions);
        chosenItem.put("quantityOptions", List.of(
                Map.of("quantity", 100, "unitPrice", new BigDecimal("6.00"), "selected", false),
                Map.of("quantity", 300, "unitPrice", new BigDecimal("5.20"), "selected", true),
                Map.of("quantity", 500, "unitPrice", new BigDecimal("4.50"), "selected", false)
        ));
        var updated = call(fixture.token(), HttpMethod.PUT, "/api/orders/" + orderId, Map.of(
                "customerId", fixture.customer(),
                "notes", "Cliente escolheu 300 un.",
                "items", List.of(chosenItem)
        ));
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().path("totalAmount").decimalValue()).isEqualByComparingTo("1560.00");
        assertThat(updated.getBody().path("items").get(0).path("quantity").asInt()).isEqualTo(300);
        assertThat(updated.getBody().path("items").get(0).path("quantityOptions")).hasSize(3);

        // 7. Approve order now succeeds
        var approved = call(fixture.token(), HttpMethod.PATCH, "/api/orders/" + orderId + "/status",
                Map.of("status", "APPROVED"));
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody().path("status").asText()).isEqualTo("APPROVED");

        // 8. PDF in APPROVED status shows only the chosen 300 option
        String approvedPdfText = pdfText(fixture, "/api/orders/" + orderId).replaceAll("\\s+", " ");
        assertThat(approvedPdfText).contains("300", "5,20", "1.560,00")
                .doesNotContain("600,00", "2.250,00");

        // 9. Single-quantity order continues working identically
        var single = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variantId, "quantity", 50, "unitPrice", new BigDecimal("6.50")))
        ));
        assertThat(single.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(single.getBody().path("totalAmount").decimalValue()).isEqualByComparingTo("325.00");
        assertThat(single.getBody().path("items").get(0).path("quantityOptions")).isEmpty();
    }

    private String pdfText(Fixture owner, String path) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        var pdf = http.exchange(path + "/pdf", HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertThat(pdf.getStatusCode()).isEqualTo(HttpStatus.OK);
        try (var reader = new PdfReader(pdf.getBody())) {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        }
    }
}
