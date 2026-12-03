package br.com.rafael.brindesmanager.product;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductFacadeIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void keepsTheLegacyContractWithVariantsAsProductIds() {
        var tenant = tenant();
        String token = tenant.user().token();
        JsonNode created = createProduct(token, "FAC-1", "Produto fachada", new BigDecimal("19.90"), "Fachada");

        assertThat(created.fieldNames()).toIterable().contains("id", "reference", "name", "description", "basePrice",
                "active", "categoryId", "categoryName", "createdAt", "updatedAt");
        assertThat(created.path("reference").asText()).isEqualTo("FAC-1");
        assertThat(created.path("basePrice").decimalValue()).isEqualByComparingTo("19.90");
        assertThat(created.path("active").asBoolean()).isTrue();
        assertThat(created.path("categoryName").asText()).isEqualTo("Fachada");
        long variantId = created.path("id").asLong();

        assertThat(jdbc.queryForObject("select count(*) from catalog_variants where id = ? and owner_company_id = ?",
                Long.class, variantId, tenant.company())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_company_variants where company_id = ? and variant_id = ?
                """, Long.class, tenant.company(), variantId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from products where company_id = ?",
                Long.class, tenant.company())).isZero();

        var detail = call(token, HttpMethod.GET, "/api/products/" + variantId, null);
        assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(detail.getBody().path("id").asLong()).isEqualTo(variantId);

        var listed = call(token, HttpMethod.GET, "/api/products", null).getBody();
        assertThat(listed.findValuesAsText("reference")).containsExactly("FAC-1");
        var dropdown = call(token, HttpMethod.GET, "/api/products/dropdown", null).getBody();
        assertThat(dropdown.get(0).path("id").asLong()).isEqualTo(variantId);
        assertThat(dropdown.get(0).path("reference").asText()).isEqualTo("FAC-1");

        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(token, HttpMethod.GET, "/api/products", null).getBody()
                .findValuesAsText("reference")).containsExactly("FAC-1");
        assertThat(call(token, HttpMethod.GET, "/api/products/dropdown", null).getBody()
                .findValuesAsText("reference")).containsExactly("FAC-1");

        var conflict = call(token, HttpMethod.POST, "/api/products", Map.of(
                "reference", "fac-1", "name", "Duplicado", "supplierId", manualSupplier(token), "basePrice", 1, "newCategoryName", "Outra"));
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(call(token, HttpMethod.POST, "/api/products", Map.of(
                "reference", "FAC-2", "name", "Inativo", "supplierId", manualSupplier(token), "basePrice", 1, "categoryId", created.path("categoryId").asLong()))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(call(token, HttpMethod.GET, "/api/products?categoryId=" + created.path("categoryId").asLong(),
                null).getBody().findValuesAsText("reference")).containsExactlyInAnyOrder("FAC-1", "FAC-2");

        var invalid = call(token, HttpMethod.POST, "/api/products", Map.of(
                "reference", "FAC-3", "name", "Preço inválido", "supplierId", manualSupplier(token), "basePrice", new BigDecimal("1.234"),
                "newCategoryName", "Fachada"));
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(List.of("FAC-1", "FAC-2")).doesNotHaveDuplicates();
    }
}
