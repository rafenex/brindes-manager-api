package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.service.ObjectStorageClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * Valida a arquitetura S3 + CloudFront único:
 * 1) Multiempresa com duas lojas distintas via X-Catalog-Domain e ?domain= mesmo quando o Host original
 *    não é encaminhado pelo CloudFront (política AllViewerExceptHostHeader).
 * 2) Isolamento e permissões de logos e prévias de orçamento via /api/images/managed-content e /api/images/{id}.
 */
class PublicCatalogCloudFrontMultiTenantIntegrationTest extends XbzCatalogTestFixtures {

    @MockitoBean
    ObjectStorageClient objectStorageClient;

    @Autowired
    ObjectMapper objectMapper;

    private final Map<String, byte[]> storedBlobs = new ConcurrentHashMap<>();

    @BeforeEach
    void setupStorage() {
        storedBlobs.clear();
        reset(objectStorageClient);
        when(objectStorageClient.isConfigured()).thenReturn(true);
        when(objectStorageClient.putPublicObject(anyString(), any(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            byte[] bytes = inv.getArgument(1);
            String url = "https://api.exemplo.com.br/api/public/storage/" + key;
            storedBlobs.put(url, bytes);
            return url;
        });
        when(objectStorageClient.readLocalObject(anyString())).thenAnswer(inv ->
                Optional.ofNullable(storedBlobs.get(inv.getArgument(0, String.class))));
        when(objectStorageClient.readManagedObject(anyString())).thenAnswer(inv ->
                Optional.ofNullable(storedBlobs.get(inv.getArgument(0, String.class))));
        when(objectStorageClient.readManagedObjectByKey(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0, String.class);
            return Optional.ofNullable(storedBlobs.get("https://api.exemplo.com.br/api/public/storage/" + key));
        });
    }

    private static byte[] createPng(int width, int height, Color color) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void resolvesTwoCompaniesWithoutOriginalHostAndEnforcesPermissionsOnQuoteLogosAndPreviews() throws Exception {
        var adminA = register();
        long companyA = company(adminA);
        trackCatalogCompany(companyA);

        var adminB = register();
        long companyB = company(adminB);
        trackCatalogCompany(companyB);

        jdbc.update("update companies set name = 'Loja Alfa Brindes', public_domain = 'loja-a.exemplo.test' where id = ?", companyA);
        jdbc.update("update companies set name = 'Loja Beta Brindes', public_domain = 'loja-b.exemplo.test' where id = ?", companyB);

        long supA = call(adminA, HttpMethod.POST, PATH, Map.of("name", "Fornecedor Alfa"), JsonNode.class).getBody().path("id").asLong();
        long catA = call(adminA, HttpMethod.POST, "/api/categories", Map.of("name", "Canecas Alfa"), JsonNode.class).getBody().path("id").asLong();
        call(adminA, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneca Exclusiva Alfa", "reference", "CF-ALFA-01", "basePrice", 20.00,
                "supplierId", supA, "categoryId", catA
        ), JsonNode.class);
        long prodA = jdbc.queryForObject("select id from catalog_products where owner_company_id = ? and reference = 'CF-ALFA-01'", Long.class, companyA);
        long varA = jdbc.queryForObject("select id from catalog_variants where product_id = ? limit 1", Long.class, prodA);
        String varAPhotoUrl = "https://api.exemplo.com.br/api/public/storage/companies/" + companyA + "/2026/12/caneca-alfa.png";
        storedBlobs.put(varAPhotoUrl, createPng(32, 32, Color.BLUE));
        jdbc.update("update catalog_variants set image_url = ? where id = ?", varAPhotoUrl, varA);
        call(adminA, HttpMethod.POST, "/api/catalog/" + prodA + "/site-proprio/publicar", null, JsonNode.class);

        long supB = call(adminB, HttpMethod.POST, PATH, Map.of("name", "Fornecedor Beta"), JsonNode.class).getBody().path("id").asLong();
        long catB = call(adminB, HttpMethod.POST, "/api/categories", Map.of("name", "Cadernos Beta"), JsonNode.class).getBody().path("id").asLong();
        call(adminB, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caderno Exclusivo Beta", "reference", "CF-BETA-01", "basePrice", 35.00,
                "supplierId", supB, "categoryId", catB
        ), JsonNode.class);
        long prodB = jdbc.queryForObject("select id from catalog_products where owner_company_id = ? and reference = 'CF-BETA-01'", Long.class, companyB);
        long varB = jdbc.queryForObject("select id from catalog_variants where product_id = ? limit 1", Long.class, prodB);
        String varBPhotoUrl = "https://api.exemplo.com.br/api/public/storage/companies/" + companyB + "/2026/12/caderno-beta.png";
        storedBlobs.put(varBPhotoUrl, createPng(32, 32, Color.RED));
        jdbc.update("update catalog_variants set image_url = ? where id = ?", varBPhotoUrl, varB);
        call(adminB, HttpMethod.POST, "/api/catalog/" + prodB + "/site-proprio/publicar", null, JsonNode.class);

        try {
            // 1. Simula CloudFront encaminhando /api/* com Host da origem da API e domínio da loja em X-Catalog-Domain
            HttpHeaders headersA = new HttpHeaders();
            headersA.set("Host", "api.exemplo.com.br");
            headersA.set("X-Catalog-Domain", "loja-a.exemplo.test");
            var homeA = http.exchange("/api/public/catalog/home", HttpMethod.GET, new HttpEntity<>(headersA), JsonNode.class);
            assertThat(homeA.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(homeA.getBody().path("company").path("name").asText()).isEqualTo("Loja Alfa Brindes");

            HttpHeaders headersB = new HttpHeaders();
            headersB.set("Host", "api.exemplo.com.br");
            headersB.set("X-Catalog-Domain", "loja-b.exemplo.test");
            var homeB = http.exchange("/api/public/catalog/home", HttpMethod.GET, new HttpEntity<>(headersB), JsonNode.class);
            assertThat(homeB.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(homeB.getBody().path("company").path("name").asText()).isEqualTo("Loja Beta Brindes");

            // 2. Canvas editor carrega foto pública via ?domain= mesmo sem Host original; loja B não acessa variante da loja A
            var photoA = http.exchange("/api/public/catalog/variant-photo/" + varA + "?domain=loja-a.exemplo.test",
                    HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class);
            assertThat(photoA.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(photoA.getBody()).isNotEmpty();

            var photoB = http.exchange("/api/public/catalog/variant-photo/" + varB + "?domain=loja-b.exemplo.test",
                    HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class);
            assertThat(photoB.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(photoB.getBody()).isNotEmpty();

            var crossPhoto = http.exchange("/api/public/catalog/variant-photo/" + varA + "?domain=loja-b.exemplo.test",
                    HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class);
            assertThat(crossPhoto.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            // 3. Envio de orçamento com logo e prévia para a Loja Alfa via X-Catalog-Domain
            byte[] logoBytes = createPng(48, 48, new Color(15, 70, 180, 255));
            byte[] composedBytes = createPng(96, 96, new Color(30, 140, 210, 255));

            Map<String, Object> quotePayload = Map.of(
                    "customerName", "Cliente Alfa",
                    "customerEmail", "cliente.alfa@exemplo.test",
                    "customerPhone", "(11) 98888-7777",
                    "items", List.of(Map.of(
                            "productId", prodA,
                            "variantId", varA,
                            "quantity", 50,
                            "customization", Map.of("logoPosX", 0.5, "logoPosY", 0.5, "logoScale", 0.35)
                    ))
            );
            MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
            multipart.add("payload", objectMapper.writeValueAsString(quotePayload));
            multipart.add("logo_0", new ByteArrayResource(logoBytes) {
                @Override public String getFilename() { return "logo-cliente.png"; }
            });
            multipart.add("composed_0", new ByteArrayResource(composedBytes) {
                @Override public String getFilename() { return "previa-cliente.png"; }
            });

            HttpHeaders quoteHeaders = new HttpHeaders();
            quoteHeaders.setContentType(MediaType.MULTIPART_FORM_DATA);
            quoteHeaders.set("Host", "api.exemplo.com.br");
            quoteHeaders.set("X-Catalog-Domain", "loja-a.exemplo.test");

            var submitRes = http.exchange("/api/public/catalog/quotes", HttpMethod.POST,
                    new HttpEntity<>(multipart, quoteHeaders), JsonNode.class);
            assertThat(submitRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long quoteId = submitRes.getBody().path("quoteId").asLong();

            var quoteDetail = call(adminA, HttpMethod.GET, "/api/quotes/" + quoteId, null, JsonNode.class);
            assertThat(quoteDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode itemNode = quoteDetail.getBody().path("draft").path("items").get(0);
            String logoUrl = itemNode.path("logoImageUrl").asText();
            String composedUrl = itemNode.path("composedImageUrl").asText();
            assertThat(logoUrl).isNotBlank();
            assertThat(composedUrl).isNotBlank();

            // 4. Foto pública do catálogo continua acessível pela rota pública /api/public/storage/**
            String publicCatalogKey = "companies/" + companyA + "/2026/12/caneca-alfa.png";
            var publicCatalogRes = http.exchange("/api/public/storage/" + publicCatalogKey,
                    HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class);
            assertThat(publicCatalogRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(publicCatalogRes.getBody()).isNotEmpty();

            // 5. Logos e prévias de orçamento exigem autenticação e permissão da empresa
            assertThat(logoUrl).contains("/companies/" + companyA + "/private/");
            assertThat(composedUrl).contains("/companies/" + companyA + "/private/");

            String encodedLogoUrl = URLEncoder.encode(logoUrl, StandardCharsets.UTF_8);
            String encodedComposedUrl = URLEncoder.encode(composedUrl, StandardCharsets.UTF_8);
            URI logoContentUri = URI.create("/api/images/managed-content?url=" + encodedLogoUrl);
            URI composedContentUri = URI.create("/api/images/managed-content?url=" + encodedComposedUrl);

            // Admin da empresa A acessa logo e prévia com 200 OK
            assertThat(getBytesWithAuth(adminA.token(), logoContentUri).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(getBytesWithAuth(adminA.token(), composedContentUri).getStatusCode()).isEqualTo(HttpStatus.OK);

            // Usuário autorizado (USER/vendedor) da própria empresa A também consegue abrir logo e prévia em Orçamentos/Pedidos
            AuthResponse regularUserA = TestAuthSupport.seedUserInCompany(
                    appUserRepository, passwordEncoder, jwtService,
                    companyRepository.findById(companyA).orElseThrow(),
                    "Vendedor Alfa", "vendedor-alfa-" + java.util.UUID.randomUUID() + "@exemplo.test", "1234", UserRole.USER);
            assertThat(getBytesWithAuth(regularUserA.token(), logoContentUri).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(getBytesWithAuth(regularUserA.token(), composedContentUri).getStatusCode()).isEqualTo(HttpStatus.OK);

            // Sem login -> 401
            assertThat(getBytesWithAuth(null, logoContentUri).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(getBytesWithAuth(null, composedContentUri).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

            // Outra empresa (Admin B) -> 404 (isolamento multiempresa)
            assertThat(getBytesWithAuth(adminB.token(), logoContentUri).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(getBytesWithAuth(adminB.token(), composedContentUri).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

            // Acesso direto pela rota pública antiga (/api/public/storage/**) é BLOQUEADO (403) sem login e para outra empresa
            String logoKey = logoUrl.substring("https://api.exemplo.com.br/api/public/storage/".length());
            String composedKey = composedUrl.substring("https://api.exemplo.com.br/api/public/storage/".length());
            assertThat(getBytesWithAuth(null, URI.create("/api/public/storage/" + logoKey)).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(getBytesWithAuth(null, URI.create("/api/public/storage/" + composedKey)).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(getBytesWithAuth(adminB.token(), URI.create("/api/public/storage/" + logoKey)).getStatusCode())
                    .isEqualTo(HttpStatus.FORBIDDEN);

            // Admin da empresa B não consegue excluir a imagem da empresa A (404), e empresa A não consegue excluir enquanto referenciada no orçamento (409)
            Long logoImageId = jdbc.queryForObject("select id from stored_images where company_id = ? and public_url = ?",
                    Long.class, companyA, logoUrl);
            assertThat(call(adminB, HttpMethod.DELETE, "/api/images/" + logoImageId, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(call(adminA, HttpMethod.DELETE, "/api/images/" + logoImageId, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.CONFLICT);
        } finally {
            jdbc.update("update companies set public_domain = null where id in (?, ?)", companyA, companyB);
            jdbc.update("delete from stored_images where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from notifications where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from store_quotes where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from products where company_id in (?, ?)", companyA, companyB);
            jdbc.update("delete from categories where company_id in (?, ?)", companyA, companyB);
        }
    }

    private org.springframework.http.ResponseEntity<byte[]> getBytesWithAuth(String token, URI uri) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
    }
}
