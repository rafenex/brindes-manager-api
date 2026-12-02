package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogSyncPreservationIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void recalculatesIntegratedPricesAndPreservesMarginsManualProductsAndOrderSnapshots() {
        var tenant = tenant();
        var fixture = fixture(tenant);
        String token = tenant.user().token();

        simulator.body = """
                [{"CodigoXbz":"P1","CodigoAmigavel":"GRP-1","Nome":"Produto XBZ","PrecoVenda":10.00,
                  "QuantidadeDisponivel":5}]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        long variantId = jdbc.queryForObject(
                "select id from catalog_variants where external_code = 'P1'", Long.class);
        jdbc.update("update catalog_company_products set margin_percent = 25 where company_id = ?",
                tenant.company());
        jdbc.update("update catalog_company_products set sale_price = 99.90 where company_id = ? and product_id = (select product_id from catalog_variants where id = ?)",
                tenant.company(), variantId);

        long manualVariant = createProduct(token, "MAN-1", "Produto manual", new BigDecimal("7.00"), "Manuais")
                .path("id").asLong();
        var order = call(token, org.springframework.http.HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", manualVariant, "quantity", 1, "unitPrice", 7))));
        assertThat(order.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = order.getBody().path("id").asLong();

        simulator.body = """
                [{"CodigoXbz":"P1","CodigoAmigavel":"GRP-1","Nome":"Produto XBZ renomeado","PrecoVenda":77.00,
                  "QuantidadeDisponivel":40}]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(jdbc.queryForObject("""
                select margin_percent from catalog_company_products
                where company_id = ? and product_id = (
                    select product_id from catalog_variants where id = ?)
                """, BigDecimal.class, tenant.company(), variantId)).isEqualByComparingTo("25");
        assertThat(jdbc.queryForObject("""
                select sale_price from catalog_company_products where company_id = ? and product_id = (select product_id from catalog_variants where id = ?)
                """, BigDecimal.class, tenant.company(), variantId)).isEqualByComparingTo("102.67");
        assertThat(jdbc.queryForObject("""
                select source_price from catalog_company_variants where company_id = ? and variant_id = ?
                """, BigDecimal.class, tenant.company(), variantId)).isEqualByComparingTo("77.00");
        assertThat(jdbc.queryForObject("""
                select source_stock from catalog_company_variants where company_id = ? and variant_id = ?
                """, Long.class, tenant.company(), variantId)).isEqualTo(40L);

        assertThat(jdbc.queryForObject("""
                select count(*) from catalog_products
                where source = 'MANUAL' and owner_company_id = ? and reference = 'MAN-1' and active
                """, Long.class, tenant.company())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                select sale_price from catalog_company_products where company_id = ? and product_id = (select product_id from catalog_variants where id = ?)
                """, BigDecimal.class, tenant.company(), manualVariant)).isEqualByComparingTo("7.00");
        assertThat(jdbc.queryForObject("""
                select count(*) from order_items
                where order_id = ? and product_reference = 'MAN-1' and product_name = 'Produto manual'
                """, Long.class, orderId)).isEqualTo(1L);

        var loaded = call(token, org.springframework.http.HttpMethod.GET, "/api/orders/" + orderId, null).getBody();
        assertThat(loaded.path("items").get(0).path("productReference").asText()).isEqualTo("MAN-1");
        assertThat(loaded.path("items").get(0).path("productName").asText()).isEqualTo("Produto manual");

        var catalog = call(token, org.springframework.http.HttpMethod.GET, "/api/catalog?q=P1", null).getBody();
        var variant = catalog.path("items").get(0).path("variants").get(0);
        assertThat(variant.path("salePrice").decimalValue()).isEqualByComparingTo("102.67");
        assertThat(catalog.path("items").get(0).path("marginPercent").decimalValue()).isEqualByComparingTo("25");
    }
}
