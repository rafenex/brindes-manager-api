package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogPricingIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void previewsAndEditsOneProductPriceWithoutCrossingCompanies() {
        var first = tenant();
        var second = tenant();
        simulator.body = """
                [{"CodigoAmigavel":"PRICING","CodigoXbz":"PR-1","CodigoComposto":"PR-1","PrecoVenda":80},
                 {"CodigoAmigavel":"PRICING","CodigoXbz":"PR-2","CodigoComposto":"PR-2","PrecoVenda":40},
                 {"CodigoAmigavel":"PRICING","CodigoXbz":"PR-3","CodigoComposto":"PR-3"}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sync(second).getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = first.user().token();
        JsonNode item = catalog(token, "?q=PRICING").path("items").get(0);
        String route = "/api/catalog/" + item.path("id").asLong() + "/pricing";
        JsonNode current = call(token, HttpMethod.GET, route, null).getBody();
        assertThat(current.path("markupPercent").isNull()).isTrue();
        String version = current.path("version").asText();
        var input = Map.of("version", version, "markupPercent", 20);
        JsonNode preview = call(token, HttpMethod.POST, route, input).getBody();
        assertPrice(preview, "PR-1", "96");
        assertPrice(preview, "PR-2", "96");
        assertPrice(preview, "PR-3", "96");
        assertThat(call(token, HttpMethod.GET, route, null).getBody().path("markupPercent").isNull()).isTrue();

        var saved = call(token, HttpMethod.PUT, route, input);
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(token, HttpMethod.PUT, route, input).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        JsonNode existing = call(token, HttpMethod.GET, route, null).getBody();
        assertThat(existing.path("markupPercent").decimalValue()).isEqualByComparingTo("20");
        var edit = Map.of("version", existing.path("version").asText(), "variantId",
                variant(existing, "PR-1").path("id").asLong(), "salePrice", 125);
        var edited = call(token, HttpMethod.PUT, route, edit);
        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().path("markupPercent").decimalValue()).isEqualByComparingTo("56.25");
        assertPrice(edited.getBody(), "PR-1", "125");
        assertPrice(edited.getBody(), "PR-2", "125");
        assertThat(call(token, HttpMethod.POST, route, Map.of("version", edited.getBody().path("version").asText(),
                "markupPercent", 150)).getBody().path("variants").get(0).path("salePrice").decimalValue()).isEqualByComparingTo("200");
        assertThat(call(second.user().token(), HttpMethod.GET, route, null).getBody().path("markupPercent").isNull())
                .isTrue();
        var outsider = register();
        assertThat(call(outsider.token(), HttpMethod.GET, route, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(asRegularUser(outsider).token(), HttpMethod.PUT, route, input).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(catalog(second.user().token(), "?priced=false&q=PRICING").path("totalItems").asLong()).isEqualTo(1);
        assertThat(catalog(token, "?priced=true&source=XBZ&q=PRICING&size=1").path("totalItems").asLong()).isEqualTo(1);
        assertThat(catalog(token, "?priced=false&q=PRICING").path("totalItems").asLong()).isZero();
        assertThat(catalog(token, "?priced=true&source=XBZ&q=PRICING&size=1&page=1").path("items").isEmpty()).isTrue();

        simulator.body = """
                [{"CodigoAmigavel":"PRICING","CodigoXbz":"PR-1","CodigoComposto":"PR-1","PrecoVenda":100},
                 {"CodigoAmigavel":"PRICING","CodigoXbz":"PR-2","CodigoComposto":"PR-2"},
                 {"CodigoAmigavel":"PRICING","CodigoXbz":"PR-3","CodigoComposto":"PR-3","PrecoVenda":8},
                 {"CodigoAmigavel":"PRICING","CodigoXbz":"PR-4","CodigoComposto":"PR-4","PrecoVenda":16}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        var stale = Map.of("version", edited.getBody().path("version").asText(), "markupPercent", 20);
        assertThat(call(token, HttpMethod.PUT, route, stale).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        JsonNode refreshed = call(token, HttpMethod.GET, route, null).getBody();
        assertPrice(refreshed, "PR-1", "156.25");
        assertPrice(refreshed, "PR-2", "156.25");
        assertPrice(refreshed, "PR-3", "156.25");
        assertPrice(refreshed, "PR-4", "156.25");
        assertThat(call(second.user().token(), HttpMethod.GET, route, null).getBody().path("markupPercent").isNull())
                .isTrue();
    }

    @Test
    void includesManualZeroPriceInThePricedFilter() {
        var owner = fixture();
        createProduct(owner, "ZERO", "Zero", BigDecimal.ZERO, "Teste");
        assertThat(catalog(owner.token(), "?priced=true&source=MANUAL").path("totalItems").asLong()).isEqualTo(1);
        assertThat(catalog(owner.token(), "?priced=false&source=MANUAL").path("totalItems").asLong()).isZero();
    }

    private JsonNode catalog(String token, String params) {
        var result = call(token, HttpMethod.GET, "/api/catalog" + params, null);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        return result.getBody();
    }

    private JsonNode variant(JsonNode group, String code) {
        for (JsonNode variant : group.path("variants")) {
            if (code.equals(variant.path("reference").asText())) return variant;
        }
        throw new AssertionError("Variação ausente: " + code);
    }

    private void assertPrice(JsonNode group, String code, String price) {
        assertThat(variant(group, code).path("salePrice").decimalValue()).isEqualByComparingTo(price);
    }
}
