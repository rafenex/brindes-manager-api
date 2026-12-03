package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierProductRulesIntegrationTest extends CatalogIntegrationSupport {
    @Test
    void requiresAnActiveSupplierFromTheCompanyAndProtectsInactiveProducts() {
        var owner = fixture();
        var other = fixture();
        long supplier = manualSupplier(owner.token());
        long foreign = manualSupplier(other.token());
        long inactive = seed(owner.company(), "Inativo", "MANUAL", false);
        var request = new HashMap<String, Object>(Map.of(
                "reference", "SUP-022", "name", "Caneca", "basePrice", BigDecimal.TEN, "newCategoryName", "Brindes"));

        assertThat(call(owner.token(), HttpMethod.POST, "/api/products", request).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        for (long invalid : new long[]{foreign, inactive}) {
            request.put("supplierId", invalid);
            assertThat(call(owner.token(), HttpMethod.POST, "/api/products", request).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        request.put("supplierId", supplier);
        var created = call(owner.token(), HttpMethod.POST, "/api/products", request);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().path("supplierId").asLong()).isEqualTo(supplier);
        assertThat(call(owner.token(), HttpMethod.DELETE, "/api/products/" + created.getBody().path("id").asLong(), null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        String path = PATH + "/" + supplier;
        assertThat(call(owner.token(), HttpMethod.GET, path, null).getBody().path("hasProducts").asBoolean()).isTrue();
        assertThat(call(owner.user(), HttpMethod.PATCH, path + "/status", Map.of("active", false), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
}
