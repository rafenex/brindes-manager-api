package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

class ProductSeoIntegrationTest extends CatalogIntegrationSupport {

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private LojaIntegradaPublicationService publicationService;

    @MockitoBean
    private LojaIntegradaClient lojaClient;

    private final List<Long> settingsCompanies = new ArrayList<>();

    @AfterEach
    void clearLojaSettings() {
        settingsCompanies.forEach(c -> {
            jdbc.update("delete from loja_publication_variants where company_id = ?", c);
            jdbc.update("delete from loja_publications where company_id = ?", c);
            jdbc.update("delete from loja_integrada_settings where company_id = ?", c);
            jdbc.update("delete from catalog_company_variants where company_id = ?", c);
            jdbc.update("delete from catalog_company_products where company_id = ?", c);
            jdbc.update("delete from catalog_variants where owner_company_id = ?", c);
            jdbc.update("delete from catalog_products where owner_company_id = ?", c);
        });
        settingsCompanies.clear();
    }

    @Test
    void generatesPreservesCustomAndLocksPublishedSlugWithMultiTenantIsolation() {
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

        // 4. Mark product as published on Loja Integrada -> seoSlugLocked becomes true and slug cannot be changed
        jdbc.update("""
                insert into loja_publications (company_id, product_id, external_id, status, published_at)
                values (?, ?, 998877, 'PUBLISHED', now())
                """, companyA, productId);

        var lockedRead = call(adminA, HttpMethod.GET, "/api/products/editor/" + productId, null, JsonNode.class);
        assertThat(lockedRead.getBody().path("seoSlugLocked").asBoolean()).isTrue();

        Map<String, Object> attemptSlugChange = new LinkedHashMap<>(customEdit);
        attemptSlugChange.put("revision", lockedRead.getBody().path("revision").asText());
        attemptSlugChange.put("seoSlug", "nova-url-nao-permitida");

        var afterLockedSave = call(adminA, HttpMethod.PUT, "/api/products/editor/" + productId, attemptSlugChange, JsonNode.class);
        assertThat(afterLockedSave.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(afterLockedSave.getBody().path("seoSlug").asText()).isEqualTo("caneca-inox-corporativa-cn-450");

        // 5. Multi-tenant isolation
        var crossCompany = call(adminB, HttpMethod.GET, "/api/products/editor/" + productId, null, String.class);
        assertThat(crossCompany.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 6. Regular USER is rejected on POST /api/products/seo/suggest (Constitution II / FR-011)
        var regularUser = asRegularUser(register());
        trackCatalogCompany(company(regularUser));
        settingsCompanies.add(company(regularUser));
        var forbiddenSuggest = call(regularUser, HttpMethod.POST, "/api/products/seo/suggest", Map.of(
                "reference", "CN-450",
                "name", "Caneca Térmica"
        ), String.class);
        assertThat(forbiddenSuggest.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 7. Validation rejects seoTitle > 70 chars and invalid seoSlug (US1/AC5, FR-004, FR-006)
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

        // 8. Product with multiple variations uses parent main reference at end of title and slug (US1/AC2, FR-003)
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

        // 9. Opening an existing product with no saved SEO auto-fills suggestions on GET without clicking generate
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

        // 10. Opening a pre-034 published product with null seo_slug auto-fills title/description but does NOT fabricate a slug
        jdbc.update("""
                insert into loja_publications (company_id, product_id, external_id, status, published_at)
                values (?, ?, 776655, 'PUBLISHED', now())
                """, companyA, multiProductId);
        var publishedNullSlugRead = call(adminA, HttpMethod.GET, "/api/products/editor/" + multiProductId, null, JsonNode.class);
        assertThat(publishedNullSlugRead.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(publishedNullSlugRead.getBody().path("seoTitle").asText()).endsWith(" - MOCH-01");
        assertThat(publishedNullSlugRead.getBody().path("seoDescription").asText()).containsIgnoringCase("Solicite seu orçamento");
        assertThat(publishedNullSlugRead.getBody().path("seoSlug").isNull()).isTrue();
        assertThat(publishedNullSlugRead.getBody().path("seoSlugLocked").asBoolean()).isTrue();
    }

    @Test
    void publishesSeoWithIdempotentRetryAndPreservesExistingRemoteSlug() throws Exception {
        var admin = register();
        long companyId = company(admin);
        trackCatalogCompany(companyId);
        settingsCompanies.add(companyId);
        long supplierId = createSupplier(admin);
        long categoryId = createCategory(admin, "Garrafas");

        // Configure Loja Integrada token
        var tokenRes = call(admin, HttpMethod.PUT, "/api/integrations/loja-integrada",
                Map.of("token", "test-seo-token-034"), JsonNode.class);
        assertThat(tokenRes.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Create product (without manually filling SEO -> auto-generated)
        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("reference", "GR-700");
        createBody.put("name", "Garrafa Térmica 700ml");
        createBody.put("description", "Garrafa de inox para brindes.");
        createBody.put("categoryId", categoryId);
        createBody.put("supplierId", supplierId);
        createBody.put("salePrice", new BigDecimal("89.90"));
        createBody.put("imageUrls", List.of());
        createBody.put("simpleStock", 50);
        createBody.put("variants", List.of());

        var created = call(admin, HttpMethod.POST, "/api/products/editor", createBody, JsonNode.class).getBody();
        long productId = created.path("id").asLong();

        AtomicInteger createCalls = new AtomicInteger();
        AtomicBoolean failSeoOnce = new AtomicBoolean(true);
        List<JsonNode> seoPutPayloads = new ArrayList<>();
        List<JsonNode> productPostPayloads = new ArrayList<>();

        when(lojaClient.publicationRequest(anyString(), anyString(), anyString(), nullable(JsonNode.class), anyString()))
                .thenAnswer(invocation -> {
                    String method = invocation.getArgument(1);
                    String path = invocation.getArgument(2);
                    JsonNode body = invocation.getArgument(3);

                    if ("GET".equals(method) && path.startsWith("/v1/categoria")) {
                        return mapper.readTree("""
                                {"objects":[{"id":10,"nome":"Garrafas"}],"meta":{"next":null}}
                                """);
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto?sku=")) {
                        return mapper.readTree("""
                                {"objects":[],"meta":{"next":null}}
                                """);
                    }
                    if ("POST".equals(method) && "/v1/produto".equals(path)) {
                        createCalls.incrementAndGet();
                        productPostPayloads.add(body);
                        return mapper.readTree("""
                                {"id":555,"sku":"GR-700","tipo":"normal","apelido":"garrafa-termica-700ml-gr-700","seo":"/api/v1/seo/888"}
                                """);
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto/555")) {
                        return mapper.readTree("""
                                {"id":555,"sku":"GR-700","nome":"Garrafa Térmica 700ml","tipo":"normal","ativo":true,"removido":false,
                                 "apelido":"garrafa-termica-700ml-gr-700","seo":"/api/v1/seo/888","categorias":["/api/v1/categoria/10/"]}
                                """);
                    }
                    if ("GET".equals(method) && "/v1/seo/888".equals(path)) {
                        return mapper.readTree("""
                                {"id":888,"title":"","description":"","keyword":"brindes"}
                                """);
                    }
                    if ("PUT".equals(method) && "/v1/seo/888".equals(path)) {
                        if (failSeoOnce.compareAndSet(true, false)) {
                            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Falha temporária ao atualizar SEO");
                        }
                        seoPutPayloads.add(body);
                        return body;
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto_imagem")) {
                        return mapper.readTree("""
                                {"objects":[],"meta":{"next":null}}
                                """);
                    }
                    return mapper.readTree("{}");
                });

        // First publish fails during SEO PUT -> product was created once and linked
        var firstAttempt = call(admin, HttpMethod.POST, "/api/catalog/" + productId + "/loja-integrada/publicar", null, String.class);
        assertThat(firstAttempt.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(createCalls.get()).isEqualTo(1);
        assertThat(productPostPayloads.getFirst().path("apelido").asText()).isEqualTo("garrafa-termica-700ml-gr-700");

        // Retry publish -> does NOT create a duplicate product, retries SEO PUT and succeeds!
        var retryAttempt = call(admin, HttpMethod.POST, "/api/catalog/" + productId + "/loja-integrada/publicar", null, JsonNode.class);
        assertThat(retryAttempt.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(createCalls.get()).isEqualTo(1);
        assertThat(seoPutPayloads).hasSize(1);
        assertThat(seoPutPayloads.getFirst().path("title").asText()).endsWith(" - GR-700");
        assertThat(seoPutPayloads.getFirst().path("description").asText()).containsIgnoringCase("Solicite seu orçamento");
        assertThat(seoPutPayloads.getFirst().path("keyword").asText()).isEqualTo("brindes");

        // Simulate product published BEFORE feature 034 (no local seo_slug) -> remote apelido preserved locally
        jdbc.update("update catalog_company_products set seo_slug = null where company_id = ? and product_id = ?", companyId, productId);
        var republish = call(admin, HttpMethod.POST, "/api/catalog/" + productId + "/loja-integrada/publicar", null, JsonNode.class);
        assertThat(republish.getStatusCode()).isEqualTo(HttpStatus.OK);
        String persistedSlug = jdbc.queryForObject(
                "select seo_slug from catalog_company_products where company_id = ? and product_id = ?",
                String.class, companyId, productId);
        assertThat(persistedSlug).isEqualTo("garrafa-termica-700ml-gr-700");

        // Update already-published product when remote SEO already matches -> zero redundant PUT /v1/seo/888 calls (US3/AC3)
        JsonNode currentSeo = seoPutPayloads.getFirst();
        String expectedTitle = currentSeo.path("title").asText();
        String expectedDesc = currentSeo.path("description").asText();
        seoPutPayloads.clear();

        when(lojaClient.publicationRequest(anyString(), anyString(), anyString(), nullable(JsonNode.class), anyString()))
                .thenAnswer(invocation -> {
                    String method = invocation.getArgument(1);
                    String path = invocation.getArgument(2);
                    JsonNode body = invocation.getArgument(3);
                    if ("GET".equals(method) && path.startsWith("/v1/categoria")) {
                        return mapper.readTree("""
                                {"objects":[{"id":10,"nome":"Garrafas"}],"meta":{"next":null}}
                                """);
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto/555")) {
                        return mapper.readTree("""
                                {"id":555,"sku":"GR-700","nome":"Garrafa Térmica 700ml","tipo":"normal","ativo":true,"removido":false,
                                 "apelido":"garrafa-termica-700ml-gr-700","seo":"/api/v1/seo/888","categorias":["/api/v1/categoria/10/"]}
                                """);
                    }
                    if ("GET".equals(method) && "/v1/seo/888".equals(path)) {
                        return mapper.createObjectNode()
                                .put("id", 888)
                                .put("title", expectedTitle)
                                .put("description", expectedDesc)
                                .put("keyword", "brindes");
                    }
                    if ("PUT".equals(method) && "/v1/seo/888".equals(path)) {
                        seoPutPayloads.add(body);
                        return body;
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto_imagem")) {
                        return mapper.readTree("""
                                {"objects":[],"meta":{"next":null}}
                                """);
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto_preco/555")) {
                        return mapper.readTree("""
                                {"cheio":"89.90","sob_consulta":false,"promocional":null}
                                """);
                    }
                    if ("GET".equals(method) && path.startsWith("/v1/produto_estoque/555")) {
                        return mapper.readTree("""
                                {"gerenciado":true,"quantidade":50,"situacao_em_estoque":0,"situacao_sem_estoque":-1}
                                """);
                    }
                    return mapper.readTree("{}");
                });

        publicationService.update(companyId, productId, () -> {});
        assertThat(seoPutPayloads).isEmpty();

        // Update local SEO title -> update() sends PUT /v1/seo/888 with new title without altering apelido (US3/AC2)
        jdbc.update("update catalog_company_products set seo_title = ?, seo_title_custom = true where company_id = ? and product_id = ?",
                "Garrafa Inox Personalizada - GR-700", companyId, productId);
        publicationService.update(companyId, productId, () -> {});
        assertThat(seoPutPayloads).hasSize(1);
        assertThat(seoPutPayloads.getFirst().path("title").asText()).isEqualTo("Garrafa Inox Personalizada - GR-700");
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
