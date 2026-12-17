package br.com.rafael.brindesmanager;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PublicCatalogIntegrationTest extends XbzCatalogTestFixtures {

    private ResponseEntity<JsonNode> publicGet(String path, String domain) {
        HttpHeaders headers = new HttpHeaders();
        if (domain != null) {
            headers.set("X-Catalog-Domain", domain);
        }
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    @Test
    void isolatesTwoCompaniesByDomainSupportsCategoryPhotosSearchAndWithdraw() {
        var adminDvr = register();
        long companyDvr = company(adminDvr);
        trackCatalogCompany(companyDvr);

        var adminEmp2 = register();
        long companyEmp2 = company(adminEmp2);
        trackCatalogCompany(companyEmp2);

        // Configure DVR & Empresa 2 domains and branding
        jdbc.update("""
                update companies
                set name = 'DVR Brindes',
                    public_domain = 'dvr.localhost',
                    public_primary_color = '#1D4ED8',
                    public_tagline = 'Brindes corporativos DVR',
                    phone = '(11) 99999-1111',
                    email = 'contato@dvr.localhost'
                where id = ?
                """, companyDvr);
        jdbc.update("""
                update companies
                set name = 'Brindes Alfa',
                    public_domain = 'empresa2.localhost',
                    public_primary_color = '#059669',
                    public_tagline = null,
                    phone = '(21) 98888-2222'
                where id = ?
                """, companyEmp2);

        // Suppliers & Categories for DVR
        long supDvr = call(adminDvr, HttpMethod.POST, PATH, Map.of("name", "Fornecedor DVR"), JsonNode.class)
                .getBody().path("id").asLong();
        long catMochilas = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Mochilas"), JsonNode.class)
                .getBody().path("id").asLong();
        long catCanetas = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas"), JsonNode.class)
                .getBody().path("id").asLong();
        long catVazia = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Categoria Sem Publicados"), JsonNode.class)
                .getBody().path("id").asLong();

        // Give Mochilas its own category photo; leave Canetas without own photo to test product fallback
        jdbc.update("update categories set image_url = 'https://cdn.example.com/cat-mochilas.jpg' where id = ?", catMochilas);

        // Products for DVR
        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Mochila Executiva DVR", "reference", "DVR-MOCH-01", "basePrice", 89.90,
                "categoryId", catMochilas, "supplierId", supDvr
        ), JsonNode.class);
        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Azul DVR", "reference", "DVR-CAN-01", "basePrice", 5.00,
                "categoryId", catCanetas, "supplierId", supDvr
        ), JsonNode.class);
        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Agenda Oculta DVR", "reference", "DVR-AGE-01", "basePrice", 25.00,
                "categoryId", catVazia, "supplierId", supDvr
        ), JsonNode.class);

        // Suppliers & Categories & Product for Empresa 2
        long supEmp2 = call(adminEmp2, HttpMethod.POST, PATH, Map.of("name", "Fornecedor Alfa"), JsonNode.class)
                .getBody().path("id").asLong();
        long catGarrafas = call(adminEmp2, HttpMethod.POST, "/api/categories", Map.of("name", "Garrafas"), JsonNode.class)
                .getBody().path("id").asLong();
        call(adminEmp2, HttpMethod.POST, "/api/products", Map.of(
                "name", "Garrafa Térmica Alfa", "reference", "ALFA-GAR-01", "basePrice", 49.90,
                "categoryId", catGarrafas, "supplierId", supEmp2
        ), JsonNode.class);

        try {
            long prodMochilaId = call(adminDvr, HttpMethod.GET, "/api/catalog?q=DVR-MOCH-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodCanetaId = call(adminDvr, HttpMethod.GET, "/api/catalog?q=DVR-CAN-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodAgendaId = call(adminDvr, HttpMethod.GET, "/api/catalog?q=DVR-AGE-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();
            long prodGarrafaId = call(adminEmp2, HttpMethod.GET, "/api/catalog?q=ALFA-GAR-01", null, JsonNode.class)
                    .getBody().path("items").get(0).path("id").asLong();

            // Set Caneta to consultative (null sale_price) and add product image for category fallback
            jdbc.update("""
                    update catalog_company_products
                    set sale_price = null, image_urls = '["https://cdn.example.com/caneta-dvr.jpg"]'::jsonb
                    where company_id = ? and product_id = ?
                    """, companyDvr, prodCanetaId);
            jdbc.update("""
                    update catalog_company_products
                    set image_urls = '["https://cdn.example.com/garrafa-alfa.jpg"]'::jsonb
                    where company_id = ? and product_id = ?
                    """, companyEmp2, prodGarrafaId);

            // Publish Mochila and Caneta on DVR's own site (Agenda stays unpublished); publish Garrafa on Empresa 2
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodMochilaId + "/site-proprio/publicar", null, JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodCanetaId + "/site-proprio/publicar", null, JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(call(adminEmp2, HttpMethod.POST, "/api/catalog/" + prodGarrafaId + "/site-proprio/publicar", null, JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);

            // 1. Unknown domain returns 404 (never falls back to DVR)
            assertThat(publicGet("/api/public/catalog/home", "desconhecido.localhost").getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            // 2. DVR home with uppercase + www. + port normalizes properly and shows only published categories
            var dvrHome = publicGet("/api/public/catalog/home", "WWW.DVR.LOCALHOST:4201");
            assertThat(dvrHome.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(dvrHome.getBody().path("company").path("name").asText()).isEqualTo("DVR Brindes");
            assertThat(dvrHome.getBody().path("company").path("primaryColor").asText()).isEqualTo("#1D4ED8");
            assertThat(dvrHome.getBody().path("company").path("tagline").asText()).isEqualTo("Brindes corporativos DVR");

            JsonNode dvrCategories = dvrHome.getBody().path("categories");
            assertThat(dvrCategories).hasSize(2);
            // Alphabetical: Canetas (fallback product photo), Mochilas (own category photo)
            assertThat(dvrCategories.get(0).path("name").asText()).isEqualTo("Canetas");
            assertThat(dvrCategories.get(0).path("imageUrl").asText()).isEqualTo("https://cdn.example.com/caneta-dvr.jpg");
            assertThat(dvrCategories.get(1).path("name").asText()).isEqualTo("Mochilas");
            assertThat(dvrCategories.get(1).path("imageUrl").asText()).isEqualTo("https://cdn.example.com/cat-mochilas.jpg");

            // 3. Empresa 2 home isolates identity and categories/products completely
            var emp2Home = publicGet("/api/public/catalog/home", "empresa2.localhost");
            assertThat(emp2Home.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(emp2Home.getBody().path("company").path("name").asText()).isEqualTo("Brindes Alfa");
            assertThat(emp2Home.getBody().path("company").path("tagline").isNull()).isTrue();
            assertThat(emp2Home.getBody().path("categories")).hasSize(1);
            assertThat(emp2Home.getBody().path("categories").get(0).path("name").asText()).isEqualTo("Garrafas");

            // 4. Search by reference and by name + estimated price vs consultative (null)
            var searchRef = publicGet("/api/public/catalog/products?q=DVR-CAN-01", "dvr.localhost");
            assertThat(searchRef.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(searchRef.getBody().path("items")).hasSize(1);
            assertThat(searchRef.getBody().path("items").get(0).path("estimatedPrice").isNull()).isTrue();

            var searchName = publicGet("/api/public/catalog/products?q=Mochila", "dvr.localhost");
            assertThat(searchName.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(searchName.getBody().path("items")).hasSize(1);
            assertThat(searchName.getBody().path("items").get(0).path("estimatedPrice").decimalValue())
                    .isEqualByComparingTo("89.90");

            // 5. Detail endpoint returns variants & blocks unpublished or cross-company products
            var detail = publicGet("/api/public/catalog/products/" + prodCanetaId, "dvr.localhost");
            assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(detail.getBody().path("product").path("reference").asText()).isEqualTo("DVR-CAN-01");
            assertThat(detail.getBody().path("product").path("variants")).isNotEmpty();

            assertThat(publicGet("/api/public/catalog/products/" + prodAgendaId, "dvr.localhost").getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(publicGet("/api/public/catalog/products/" + prodGarrafaId, "dvr.localhost").getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            // 6. Withdrawing Caneta from own site immediately removes it from detail, search, and home categories
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodCanetaId + "/site-proprio/retirar", null, JsonNode.class)
                    .getStatusCode()).isEqualTo(HttpStatus.OK);

            assertThat(publicGet("/api/public/catalog/products/" + prodCanetaId, "dvr.localhost").getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
            var homeAfterWithdraw = publicGet("/api/public/catalog/home", "dvr.localhost");
            assertThat(homeAfterWithdraw.getBody().path("categories")).hasSize(1);
            assertThat(homeAfterWithdraw.getBody().path("categories").get(0).path("name").asText()).isEqualTo("Mochilas");

            // 7. Re-publish Caneta with optional price in the same operation, then switch back to consultative (null)
            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodCanetaId + "/site-proprio/publicar",
                    Map.of("updatePrice", true, "salePrice", 14.50), JsonNode.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
            var canetaPriced = publicGet("/api/public/catalog/products/" + prodCanetaId, "dvr.localhost");
            assertThat(canetaPriced.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(canetaPriced.getBody().path("product").path("estimatedPrice").decimalValue())
                    .isEqualByComparingTo("14.50");

            assertThat(call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodCanetaId + "/site-proprio/publicar",
                    new java.util.HashMap<String, Object>() {{ put("updatePrice", true); put("salePrice", null); }},
                    JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
            var canetaConsultative = publicGet("/api/public/catalog/products/" + prodCanetaId, "dvr.localhost");
            assertThat(canetaConsultative.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(canetaConsultative.getBody().path("product").path("estimatedPrice").isNull()).isTrue();
        } finally {
            jdbc.update("update companies set public_domain = null, public_primary_color = null, public_tagline = null where id in (?, ?)",
                    companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from categories where company_id in (?, ?)", companyDvr, companyEmp2);
        }
    }
}
