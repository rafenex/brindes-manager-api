package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogSyncCanonicalIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void updatesEveryCanonicalRegistrationAndOriginField() {
        var tenant = tenant();
        fixture(tenant);

        simulator.body = body("Nome antigo", "Descrição antiga", "Azul", "Canecas", "Cerâmica",
                "https://example.test/antiga.png", 1.0, 2.0, 3.0, 10.00, 5);
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        simulator.body = body("Nome novo", "Descrição nova", "Vermelho", "Canecas novas", "Porcelana",
                "https://example.test/nova.png", 8.25, 7.5, 6.75, 42.90, 17);
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> row = jdbc.queryForMap("""
                select p.reference, p.name as product_name, p.active,
                       v.name, v.description, v.primary_color, v.source_category,
                       v.image_url, v.height, v.width, v.depth, v.active as variant_active,
                       cv.source_price, cv.source_stock, cv.stock_reported_in_latest,
                       cv.confirmation_status, cp.supplier_id
                from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.company_id = cv.company_id and cp.product_id = p.id
                where cv.company_id = ? and v.external_code = 'C1'
                """, tenant.company());

        assertThat(row.get("reference")).isEqualTo("GRP-1");
        assertThat(row.get("name")).isEqualTo("Nome novo");
        assertThat(row.get("description")).isEqualTo("Descrição nova");
        assertThat(row.get("primary_color")).isEqualTo("Vermelho");
        assertThat(row.get("source_category")).isEqualTo("Canecas novas");
        assertThat(row.get("image_url")).isEqualTo("https://example.test/nova.png");
        assertThat((BigDecimal) row.get("height")).isEqualByComparingTo("8.25");
        assertThat((BigDecimal) row.get("width")).isEqualByComparingTo("7.5");
        assertThat((BigDecimal) row.get("depth")).isEqualByComparingTo("6.75");
        assertThat((BigDecimal) row.get("source_price")).isEqualByComparingTo("42.90");
        assertThat(row.get("source_stock")).isEqualTo(17L);
        assertThat(row.get("stock_reported_in_latest")).isEqualTo(true);
        assertThat(row.get("confirmation_status")).isEqualTo("PRESENT");
        assertThat(row.get("supplier_id")).isEqualTo(tenant.supplier());
        assertThat(row.get("active")).isEqualTo(true);
        assertThat(row.get("variant_active")).isEqualTo(true);

        var catalog = call(tenant.user().token(), org.springframework.http.HttpMethod.GET,
                "/api/catalog?q=C1", null).getBody();
        var variant = catalog.path("items").get(0).path("variants").get(0);
        assertThat(variant.path("sourcePrice").decimalValue()).isEqualByComparingTo("42.90");
        assertThat(variant.path("stockQuantity").asLong()).isEqualTo(17);
        assertThat(variant.path("available").asBoolean()).isTrue();
    }

    @Test
    void showsARegroupedVariantToBothImportersWithTheirOwnPrices() {
        var first = tenant();
        var second = tenant();

        simulator.body = """
                [{"CodigoXbz":"C2","CodigoAmigavel":"ORIGINAL","Nome":"Original","PrecoVenda":10}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sync(second).getStatusCode()).isEqualTo(HttpStatus.OK);

        simulator.body = """
                [{"CodigoXbz":"C2","CodigoAmigavel":"NOVO","Nome":"Novo","PrecoVenda":25}]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);

        var firstCatalog = call(first.user().token(), HttpMethod.GET, "/api/catalog", null).getBody();
        var secondCatalog = call(second.user().token(), HttpMethod.GET, "/api/catalog", null).getBody();
        assertThat(firstCatalog.path("items").size()).isEqualTo(1);
        assertThat(secondCatalog.path("items").size()).isEqualTo(1);
        var firstGroup = firstCatalog.path("items").get(0);
        var secondGroup = secondCatalog.path("items").get(0);
        assertThat(firstGroup.path("reference").asText()).isEqualTo("NOVO");
        assertThat(secondGroup.path("reference").asText()).isEqualTo("NOVO");
        assertThat(firstGroup.path("variants").get(0).path("sourcePrice").decimalValue()).isEqualByComparingTo("25");
        assertThat(secondGroup.path("variants").get(0).path("sourcePrice").decimalValue()).isEqualByComparingTo("10");
    }

    private static String body(String name, String description, String color, String category, String subcategory,
                               String image, double height, double width, double depth, double price, long stock) {
        return String.format(Locale.ROOT, """
                [{"CodigoXbz":"C1","CodigoAmigavel":"GRP-1","Nome":"%s","Descricao":"%s",
                  "CorWebPrincipal":"%s","CorWebSecundaria":"Branco","WebTipo":"%s","WebSubTipo":"%s",
                  "ImageLink":"%s","Altura":%s,"Largura":%s,"Profundidade":%s,
                  "PrecoVenda":%s,"QuantidadeDisponivel":%d}]
                """, name, description, color, category, subcategory, image, height, width, depth, price, stock);
    }
}
