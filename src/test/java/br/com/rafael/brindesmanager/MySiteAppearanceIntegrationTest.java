package br.com.rafael.brindesmanager;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MySiteAppearanceIntegrationTest extends XbzCatalogTestFixtures {

    private ResponseEntity<JsonNode> publicGet(String path, String domain) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Catalog-Domain", domain);
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    @Test
    void configuresAppearanceBannersHighlightsAndIsolatesByCompany() {
        var adminA = register();
        long companyA = company(adminA);
        trackCatalogCompany(companyA);

        var adminB = register();
        long companyB = company(adminB);
        trackCatalogCompany(companyB);

        jdbc.update("update companies set name = 'DVR Site', public_domain = 'dvr-mysite.localhost' where id = ?", companyA);
        jdbc.update("update companies set name = 'Beta Site', public_domain = 'beta-mysite.localhost' where id = ?", companyB);

        long supA = call(adminA, HttpMethod.POST, PATH, Map.of("name", "Forn A MySite"), JsonNode.class).getBody().path("id").asLong();
        long catA1 = call(adminA, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas"), JsonNode.class).getBody().path("id").asLong();
        long catA2 = call(adminA, HttpMethod.POST, "/api/categories", Map.of("name", "Garrafas"), JsonNode.class).getBody().path("id").asLong();

        call(adminA, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Alpha", "reference", "MS-A1", "basePrice", 10.00,
                "supplierId", supA, "categoryId", catA1
        ), JsonNode.class);
        call(adminA, HttpMethod.POST, "/api/products", Map.of(
                "name", "Garrafa Beta", "reference", "MS-A2", "basePrice", 40.00,
                "supplierId", supA, "categoryId", catA2
        ), JsonNode.class);

        long prodA1 = jdbc.queryForObject("select id from catalog_products where owner_company_id = ? and reference = 'MS-A1'", Long.class, companyA);
        long prodA2 = jdbc.queryForObject("select id from catalog_products where owner_company_id = ? and reference = 'MS-A2'", Long.class, companyA);
        call(adminA, HttpMethod.POST, "/api/catalog/" + prodA1 + "/site-proprio/publicar", null, JsonNode.class);
        call(adminA, HttpMethod.POST, "/api/catalog/" + prodA2 + "/site-proprio/publicar", null, JsonNode.class);

        try {
            // 1. Update appearance (colors, slogan, commercial info, WhatsApp, social links)
            var appRes = call(adminA, HttpMethod.PUT, "/api/my-site/appearance", Map.ofEntries(
                    Map.entry("logoUrl", "https://cdn.example.test/logo-dvr.png"),
                    Map.entry("primaryColor", "#1E3A5F"),
                    Map.entry("secondaryColor", "#F59E0B"),
                    Map.entry("tagline", "Brindes que marcam sua empresa"),
                    Map.entry("phone", "(11) 3333-4444"),
                    Map.entry("email", "contato@dvr.test"),
                    Map.entry("address", "Av. Paulista, 1000"),
                    Map.entry("businessHours", "Seg a Sex, 8h às 18h"),
                    Map.entry("whatsapp", "5511999998888"),
                    Map.entry("instagramUrl", "https://instagram.com/dvrbrindes"),
                    Map.entry("facebookUrl", "https://facebook.com/dvrbrindes"),
                    Map.entry("linkedinUrl", "https://linkedin.com/company/dvrbrindes"),
                    Map.entry("websiteUrl", "https://dvrbrindes.com.br")
            ), JsonNode.class);
            assertThat(appRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(appRes.getBody().path("secondaryColor").asText()).isEqualTo("#F59E0B");

            // 2. Update banners (2 active + 1 inactive, ordered)
            var banRes = call(adminA, HttpMethod.PUT, "/api/my-site/banners", Map.of(
                    "banners", List.of(
                            Map.of("imageUrl", "https://cdn.example.test/b1.jpg", "title", "Banner 1", "linkUrl", "/produtos", "active", true),
                            Map.of("imageUrl", "https://cdn.example.test/b2.jpg", "title", "Banner Oculto", "linkUrl", "", "active", false),
                            Map.of("imageUrl", "https://cdn.example.test/b3.jpg", "title", "Banner 3", "linkUrl", "https://dvrbrindes.com.br", "active", true)
                    )
            ), JsonNode.class);
            assertThat(banRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(banRes.getBody()).hasSize(3);

            // 3. Configure category order (Garrafas first, Canetas second) and featured product (Garrafa Beta only)
            var hlRes = call(adminA, HttpMethod.PUT, "/api/my-site/highlights", Map.of(
                    "categories", List.of(
                            Map.of("id", catA2, "featured", true, "sortOrder", 0),
                            Map.of("id", catA1, "featured", true, "sortOrder", 1)
                    ),
                    "products", List.of(
                            Map.of("id", prodA2, "featured", true, "sortOrder", 0),
                            Map.of("id", prodA1, "featured", false, "sortOrder", 1)
                    )
            ), JsonNode.class);
            assertThat(hlRes.getStatusCode()).isEqualTo(HttpStatus.OK);

            // 4. Public home for Company A reflects everything accurately
            var homeA = publicGet("/api/public/catalog/home", "dvr-mysite.localhost");
            assertThat(homeA.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode compA = homeA.getBody().path("company");
            assertThat(compA.path("primaryColor").asText()).isEqualTo("#1E3A5F");
            assertThat(compA.path("secondaryColor").asText()).isEqualTo("#F59E0B");
            assertThat(compA.path("tagline").asText()).isEqualTo("Brindes que marcam sua empresa");
            assertThat(compA.path("whatsapp").asText()).isEqualTo("5511999998888");
            assertThat(compA.path("instagramUrl").asText()).isEqualTo("https://instagram.com/dvrbrindes");
            assertThat(compA.path("businessHours").asText()).isEqualTo("Seg a Sex, 8h às 18h");

            JsonNode bannersA = homeA.getBody().path("banners");
            assertThat(bannersA).hasSize(2);
            assertThat(bannersA.get(0).path("title").asText()).isEqualTo("Banner 1");
            assertThat(bannersA.get(1).path("title").asText()).isEqualTo("Banner 3");

            JsonNode catsA = homeA.getBody().path("categories");
            assertThat(catsA).hasSize(2);
            assertThat(catsA.get(0).path("name").asText()).isEqualTo("Garrafas");
            assertThat(catsA.get(1).path("name").asText()).isEqualTo("Canetas");

            JsonNode featuredA = homeA.getBody().path("featuredProducts");
            assertThat(featuredA).hasSize(1);
            assertThat(featuredA.get(0).path("name").asText()).isEqualTo("Garrafa Beta");

            // 5. Company B remains completely isolated
            var homeB = publicGet("/api/public/catalog/home", "beta-mysite.localhost");
            assertThat(homeB.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(homeB.getBody().path("banners")).isEmpty();
            assertThat(homeB.getBody().path("company").path("secondaryColor").isNull()).isTrue();
            assertThat(homeB.getBody().path("company").path("whatsapp").isNull()).isTrue();
            assertThat(homeB.getBody().path("categories")).isEmpty();
            assertThat(homeB.getBody().path("featuredProducts")).isEmpty();
        } finally {
            jdbc.update("update companies set public_domain = null where id in (?, ?)", companyA, companyB);
            jdbc.update("delete from company_site_banners where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from categories where company_id in (?, ?)", companyA, companyB);
        }
    }
}
