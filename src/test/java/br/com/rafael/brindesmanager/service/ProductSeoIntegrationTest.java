package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductSeoIntegrationTest extends CatalogIntegrationSupport {

    private final List<Long> settingsCompanies = new ArrayList<>();

    @AfterEach
    void clearCatalogData() {
        settingsCompanies.forEach(c -> {
            jdbc.update("delete from catalog_company_variants where company_id = ?", c);
            jdbc.update("delete from catalog_company_products where company_id = ?", c);
            jdbc.update("delete from catalog_variants where owner_company_id = ?", c);
            jdbc.update("delete from catalog_products where owner_company_id = ?", c);
        });
        settingsCompanies.clear();
    }

    @Test
    void generatesAndPreservesCustomSeoWithMultiTenantIsolation() {
        var adminA = register();
        long companyA = company(adminA);
        trackCatalogCompany(companyA);
        settingsCompanies.add(companyA);
        var adminB = register();
        long companyB = company(adminB);
        trackCatalogCompany(companyB);
        settingsCompanies.add(companyB);

        long supplierId = createSupplier(adminA);
        long categoryId = createCategory(adminA, "Canecas");

        // 1. Create product without SEO fields -> auto-generated commercial SEO
        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("reference", "CN-450");
        createBody.put("name", "Caneca Térmica Inox 450ml");
        createBody.put("description", "Caneca com parede dupla a vácuo.");
        createBody.put("categoryId", categoryId);
        createBody.put("supplierId", supplierId);
        createBody.put("salePrice", new BigDecimal("59.90"));
        createBody.put("imageUrls", List.of());
        createBody.put("simpleStock", 120);
        createBody.put("variants", List.of());

        var createdRes = call(adminA, HttpMethod.POST, "/api/products/editor", createBody, JsonNode.class);
        assertThat(createdRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode created = createdRes.getBody();
        long productId = created.path("id").asLong();

        assertThat(created.path("seoTitle").asText())
                .hasSizeLessThanOrEqualTo(70)
                .endsWith(" - CN-450");
        assertThat(created.path("seoSlug").asText())
                .matches("^[a-z0-9]+(?:-[a-z0-9]+)*$")
                .endsWith("-cn-450");
        assertThat(created.path("seoDescription").asText())
                .hasSizeLessThanOrEqualTo(160)
                .containsIgnoringCase("Solicite seu orçamento");
        assertThat(created.path("seoSlugLocked").asBoolean()).isFalse();

        // 2. Suggest endpoint works for ADMIN
        var suggestRes = call(adminA, HttpMethod.POST, "/api/products/seo/suggest", Map.of(
                "reference", "CN-450",
                "name", "Caneca Térmica Inox 450ml",
                "description", "Caneca com tampa vedante",
                "categoryId", categoryId,
                "colors", List.of("Preto", "Prata")
        ), JsonNode.class);
        assertThat(suggestRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(suggestRes.getBody().path("seoTitle").asText()).endsWith(" - CN-450");

        // 3. Edit SEO manually -> preserved on subsequent edits
        Map<String, Object> customEdit = new LinkedHashMap<>(createBody);
        customEdit.put("revision", created.path("revision").asText());
        customEdit.put("simpleVariantId", created.path("simpleVariant").path("id").asLong());
        customEdit.put("seoTitle", "Caneca Inox Corporativa Exclusiva - CN-450");
        customEdit.put("seoDescription", "Personalize a Caneca Inox 450ml com sua marca. Solicite orçamento agora!");
        customEdit.put("seoSlug", "caneca-inox-corporativa-cn-450");
        customEdit.put("seoTitleCustom", true);
        customEdit.put("seoDescriptionCustom", true);
        customEdit.put("seoSlugCustom", true);

        var updatedRes = call(adminA, HttpMethod.PUT, "/api/products/editor/" + productId, customEdit, JsonNode.class);
        assertThat(updatedRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode updated = updatedRes.getBody();
        assertThat(updated.path("seoTitle").asText()).isEqualTo("Caneca Inox Corporativa Exclusiva - CN-450");
        assertThat(updated.path("seoTitleCustom").asBoolean()).isTrue();
        assertThat(updated.path("seoSlug").asText()).isEqualTo("caneca-inox-corporativa-cn-450");
        assertThat(updated.path("seoSlugLocked").asBoolean()).isFalse();

        // 4. Multi-tenant isolation
        var crossCompany = call(adminB, HttpMethod.GET, "/api/products/editor/" + productId, null, String.class);
        assertThat(crossCompany.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 5. Regular USER is rejected on POST /api/products/seo/suggest
        var regularUser = asRegularUser(register());
        trackCatalogCompany(company(regularUser));
        settingsCompanies.add(company(regularUser));
        var forbiddenSuggest = call(regularUser, HttpMethod.POST, "/api/products/seo/suggest", Map.of(
                "reference", "CN-450",
                "name", "Caneca Térmica"
        ), String.class);
        assertThat(forbiddenSuggest.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 6. Validation rejects seoTitle > 70 chars and invalid seoSlug
        Map<String, Object> invalidTitleBody = new LinkedHashMap<>(createBody);
        invalidTitleBody.put("reference", "CN-451");
        invalidTitleBody.put("seoTitle", "A".repeat(71));
        var invalidTitleRes = call(adminA, HttpMethod.POST, "/api/products/editor", invalidTitleBody, String.class);
        assertThat(invalidTitleRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        Map<String, Object> invalidSlugBody = new LinkedHashMap<>(createBody);
        invalidSlugBody.put("reference", "CN-452");
        invalidSlugBody.put("seoSlug", "URL Inválida/Com Espaço");
        var invalidSlugRes = call(adminA, HttpMethod.POST, "/api/products/editor", invalidSlugBody, String.class);
        assertThat(invalidSlugRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 7. Product with multiple variations uses parent main reference at end of title and slug
        Map<String, Object> multiVariantBody = new LinkedHashMap<>(createBody);
        multiVariantBody.put("reference", "MOCH-01");
        multiVariantBody.put("name", "Mochila Executiva Notebook");
        multiVariantBody.put("variants", List.of(
                Map.of("reference", "MOCH-01-AZ", "color", "Azul", "size", "G", "stock", 30, "imageUrls", List.of()),
                Map.of("reference", "MOCH-01-PR", "color", "Preto", "size", "M", "stock", 40, "imageUrls", List.of())
        ));
        var multiRes = call(adminA, HttpMethod.POST, "/api/products/editor", multiVariantBody, JsonNode.class);
        assertThat(multiRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(multiRes.getBody().path("seoTitle").asText()).endsWith(" - MOCH-01");
        assertThat(multiRes.getBody().path("seoSlug").asText()).endsWith("-moch-01");

        // 8. Opening an existing product with no saved SEO auto-fills suggestions on GET without clicking generate
        long multiProductId = multiRes.getBody().path("id").asLong();
        jdbc.update("""
                update catalog_company_products
                set seo_title = null, seo_description = null, seo_slug = null,
                    seo_title_custom = false, seo_description_custom = false, seo_slug_custom = false
                where company_id = ? and product_id = ?
                """, companyA, multiProductId);

        var autoFilledRead = call(adminA, HttpMethod.GET, "/api/products/editor/" + multiProductId, null, JsonNode.class);
        assertThat(autoFilledRead.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(autoFilledRead.getBody().path("seoTitle").asText()).endsWith(" - MOCH-01");
        assertThat(autoFilledRead.getBody().path("seoDescription").asText()).containsIgnoringCase("Solicite seu orçamento");
        assertThat(autoFilledRead.getBody().path("seoSlug").asText()).endsWith("-moch-01");
        assertThat(autoFilledRead.getBody().path("seoTitleCustom").asBoolean()).isFalse();
        assertThat(autoFilledRead.getBody().path("seoSlugLocked").asBoolean()).isFalse();
    }

    private long createSupplier(br.com.rafael.brindesmanager.dto.response.AuthResponse admin) {
        var res = call(admin, HttpMethod.POST, PATH, Map.of("name", "Fornecedor SEO"), JsonNode.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody().path("id").asLong();
    }

    private long createCategory(br.com.rafael.brindesmanager.dto.response.AuthResponse admin, String name) {
        var res = call(admin, HttpMethod.POST, "/api/categories", Map.of("name", name), JsonNode.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody().path("id").asLong();
    }
}
