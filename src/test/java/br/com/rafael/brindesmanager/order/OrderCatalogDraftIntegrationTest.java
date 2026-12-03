package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCatalogDraftIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void rollsBackProductsAndCategoriesCreatedInsideAFailingOrder() {
        var fixture = fixture();
        var body = Map.of(
                "customerId", fixture.customer(),
                "productDrafts", List.of(Map.of("key", "p1", "reference", "DRAFT-1", "name", "Rascunho",
                        "basePrice", 10, "supplierId", manualSupplier(fixture.token()), "categoryDraftKey", "c")),
                "categoryDrafts", List.of(Map.of("key", "c", "name", "Categoria do pedido")),
                "items", List.of(Map.of("productDraftKey", "p1", "quantity", 1),
                        Map.of("productId", Long.MAX_VALUE, "quantity", 1)));

        assertThat(call(fixture.token(), HttpMethod.POST, "/api/orders", body).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products where owner_company_id = ? and source = 'MANUAL'
                """, Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_variants where owner_company_id = ?
                """, Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from categories where company_id = ?",
                Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from customer_orders where company_id = ?",
                Long.class, fixture.company())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from customer_orders where customer_id = ?",
                Long.class, fixture.customer())).isZero();
    }
}
