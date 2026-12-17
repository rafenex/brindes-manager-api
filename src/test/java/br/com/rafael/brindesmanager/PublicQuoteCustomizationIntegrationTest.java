package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.ImageStorageService;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

class PublicQuoteCustomizationIntegrationTest extends XbzCatalogTestFixtures {

    @MockitoBean
    ObjectStorageClient objectStorageClient;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    ImageStorageService imageStorageService;

    private final Map<String, byte[]> storedBlobs = new ConcurrentHashMap<>();

    @BeforeEach
    void setupStorage() {
        storedBlobs.clear();
        reset(objectStorageClient);
        when(objectStorageClient.isConfigured()).thenReturn(true);
        when(objectStorageClient.putPublicObject(anyString(), any(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            byte[] bytes = inv.getArgument(1);
            String url = "https://cdn.test.local/" + key;
            storedBlobs.put(url, bytes);
            return url;
        });
        when(objectStorageClient.readLocalObject(anyString())).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            return Optional.ofNullable(storedBlobs.get(url));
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
    void submitsMultipartQuoteWithCustomizationPreservesOnConversionAndGeneratesPdf() throws Exception {
        var adminDvr = register();
        long companyDvr = company(adminDvr);
        trackCatalogCompany(companyDvr);

        var adminEmp2 = register();
        long companyEmp2 = company(adminEmp2);
        trackCatalogCompany(companyEmp2);

        jdbc.update("update companies set name = 'DVR Custom', public_domain = 'dvr-custom.localhost' where id = ?", companyDvr);
        jdbc.update("update companies set name = 'Emp2 Custom', public_domain = 'emp2-custom.localhost' where id = ?", companyEmp2);

        long supDvr = call(adminDvr, HttpMethod.POST, PATH, Map.of("name", "Forn DVR Custom"), JsonNode.class).getBody().path("id").asLong();
        long catDvr = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Canetas Custom"), JsonNode.class).getBody().path("id").asLong();

        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Caneta Azul Custom", "reference", "CUST-01", "basePrice", 15.00,
                "supplierId", supDvr, "categoryId", catDvr
        ), JsonNode.class);
        long prodId = jdbc.queryForObject(
                "select id from catalog_products where owner_company_id = ? and reference = 'CUST-01'",
                Long.class, companyDvr);
        long variantId = jdbc.queryForObject(
                "select id from catalog_variants where product_id = ? limit 1",
                Long.class, prodId);
        jdbc.update("update catalog_variants set image_url = 'https://cdn.example.test/caneta-original.png' where id = ?", variantId);
        call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodId + "/site-proprio/publicar", null, JsonNode.class);

        try {
            byte[] logoBytes = createPng(64, 64, new Color(10, 80, 200, 255));
            byte[] composedBytes = createPng(128, 128, new Color(20, 120, 220, 255));

            Map<String, Object> payload = Map.of(
                    "customerName", "Carlos Personalizado",
                    "customerEmail", "carlos@cliente.com",
                    "customerPhone", "(11) 97777-6666",
                    "notes", "Aplicar logo centralizada",
                    "items", List.of(
                            Map.of(
                                    "productId", prodId,
                                    "variantId", variantId,
                                    "quantity", 100,
                                    "customization", Map.of(
                                            "logoPosX", 0.42,
                                            "logoPosY", 0.58,
                                            "logoScale", 0.40,
                                            "logoRotation", 15.0,
                                            "logoRemoveWhiteBg", true,
                                            "logoWhiteBgMode", "ALL_WHITE",
                                            "productRotation", 90,
                                            "customTexts", List.of(
                                                    Map.of("id", "t1", "text", "(11) 99999-8888", "posX", 0.5, "posY", 0.75, "fontSize", 0.06, "color", "#FFFFFF", "rotation", 0.0),
                                                    Map.of("id", "t2", "text", "www.empresa.com.br", "posX", 0.5, "posY", 0.85, "fontSize", 0.045, "color", "#111827", "rotation", -5.0)
                                            )
                                    )
                            ),
                            Map.of(
                                    "productId", prodId,
                                    "variantId", variantId,
                                    "quantity", 50
                            )
                    )
            );

            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("payload", objectMapper.writeValueAsString(payload));
            body.add("logo_0", new ByteArrayResource(logoBytes) {
                @Override public String getFilename() { return "minha-logo.png"; }
            });
            body.add("composed_0", new ByteArrayResource(composedBytes) {
                @Override public String getFilename() { return "previa-composta.png"; }
            });

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            headers.set("X-Catalog-Domain", "dvr-custom.localhost");

            var submitRes = http.exchange("/api/public/catalog/quotes", HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
            assertThat(submitRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long quoteId = submitRes.getBody().path("quoteId").asLong();
            assertThat(submitRes.getBody().path("itemsCount").asInt()).isEqualTo(2);

            // Admin DVR sees customization URLs and parameters in quote detail
            var detailRes = call(adminDvr, HttpMethod.GET, "/api/quotes/" + quoteId, null, JsonNode.class);
            assertThat(detailRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode quoteItems = detailRes.getBody().path("draft").path("items");
            assertThat(quoteItems).hasSize(2);
            String logoUrl = quoteItems.get(0).path("logoImageUrl").asText();
            String composedUrl = quoteItems.get(0).path("composedImageUrl").asText();
            assertThat(logoUrl).contains("companies/" + companyDvr + "/");
            assertThat(composedUrl).contains("companies/" + companyDvr + "/");
            assertThat(quoteItems.get(0).path("logoPosX").asDouble()).isEqualTo(0.42);
            assertThat(quoteItems.get(0).path("logoPosY").asDouble()).isEqualTo(0.58);
            assertThat(quoteItems.get(0).path("logoScale").asDouble()).isEqualTo(0.40);
            assertThat(quoteItems.get(0).path("logoRotation").asDouble()).isEqualTo(15.0);
            assertThat(quoteItems.get(0).path("logoRemoveWhiteBg").asBoolean()).isTrue();
            assertThat(quoteItems.get(0).path("logoWhiteBgMode").asText()).isEqualTo("ALL_WHITE");
            assertThat(quoteItems.get(0).path("productRotation").asInt()).isEqualTo(90);
            assertThat(quoteItems.get(0).path("customTexts")).hasSize(2);
            assertThat(quoteItems.get(0).path("customTexts").get(0).path("text").asText()).isEqualTo("(11) 99999-8888");
            assertThat(quoteItems.get(1).path("composedImageUrl").isNull() || quoteItems.get(1).path("composedImageUrl").asText().isEmpty()).isTrue();

            // Empresa 2 cannot access DVR's quote or managed images
            assertThat(call(adminEmp2, HttpMethod.GET, "/api/quotes/" + quoteId, null, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(call(adminEmp2, HttpMethod.GET, "/api/images/managed-content?url=" + logoUrl, null, byte[].class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            // Convert quote to definitive order and verify 039 fields are preserved
            var orderRes = call(adminDvr, HttpMethod.POST, "/api/quotes/" + quoteId + "/create-order", null, JsonNode.class);
            assertThat(orderRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(orderRes.getBody().path("origin").asText()).isEqualTo("SITE_PROPRIO");
            long orderId = orderRes.getBody().path("id").asLong();

            JsonNode orderItems = orderRes.getBody().path("items");
            assertThat(orderItems).hasSize(2);
            assertThat(orderItems.get(0).path("logoImageUrl").asText()).isEqualTo(logoUrl);
            assertThat(orderItems.get(0).path("composedImageUrl").asText()).isEqualTo(composedUrl);
            assertThat(orderItems.get(0).path("logoPosX").asDouble()).isEqualTo(0.42);
            assertThat(orderItems.get(0).path("logoPosY").asDouble()).isEqualTo(0.58);
            assertThat(orderItems.get(0).path("logoScale").asDouble()).isEqualTo(0.40);
            assertThat(orderItems.get(0).path("logoRotation").asDouble()).isEqualTo(15.0);
            assertThat(orderItems.get(0).path("logoRemoveWhiteBg").asBoolean()).isTrue();
            assertThat(orderItems.get(0).path("logoWhiteBgMode").asText()).isEqualTo("ALL_WHITE");
            assertThat(orderItems.get(0).path("productRotation").asInt()).isEqualTo(90);
            assertThat(orderItems.get(0).path("customTexts")).hasSize(2);
            assertThat(orderItems.get(0).path("customTexts").get(0).path("text").asText()).isEqualTo("(11) 99999-8888");
            assertThat(orderItems.get(0).path("customTexts").get(1).path("color").asText()).isEqualTo("#111827");
            assertThat(orderItems.get(1).path("composedImageUrl").isNull()).isTrue();

            // Original catalog variant image remains untouched
            String catalogImg = jdbc.queryForObject(
                    "select image_url from catalog_variants where id = ?", String.class, variantId);
            assertThat(catalogImg).isEqualTo("https://cdn.example.test/caneta-original.png");

            // PDF generation succeeds with composed image
            var pdfRes = call(adminDvr, HttpMethod.GET, "/api/orders/" + orderId + "/pdf", null, byte[].class);
            assertThat(pdfRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(pdfRes.getBody()).isNotNull();
            assertThat(new String(pdfRes.getBody(), 0, 5)).isEqualTo("%PDF-");
        } finally {
            jdbc.update("update companies set public_domain = null where id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from stored_images where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from notifications where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from store_quotes where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from order_items where order_id in (select id from customer_orders where company_id in (?, ?))", companyDvr, companyEmp2);
            jdbc.update("delete from customer_orders where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from customers where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from categories where company_id in (?, ?)", companyDvr, companyEmp2);
        }
    }

    @Test
    void submitsMultipartQuoteWithMultipleElementsPreservesLayerOrderLimitsAndProtectsStorage() throws Exception {
        var adminDvr = register();
        long companyDvr = company(adminDvr);
        trackCatalogCompany(companyDvr);

        var adminEmp2 = register();
        long companyEmp2 = company(adminEmp2);
        trackCatalogCompany(companyEmp2);

        jdbc.update("update companies set name = 'DVR Multi', public_domain = 'dvr-multi.localhost' where id = ?", companyDvr);
        jdbc.update("update companies set name = 'Emp2 Multi', public_domain = 'emp2-multi.localhost' where id = ?", companyEmp2);

        long supDvr = call(adminDvr, HttpMethod.POST, PATH, Map.of("name", "Forn DVR Multi"), JsonNode.class).getBody().path("id").asLong();
        long catDvr = call(adminDvr, HttpMethod.POST, "/api/categories", Map.of("name", "Garrafas Multi"), JsonNode.class).getBody().path("id").asLong();

        call(adminDvr, HttpMethod.POST, "/api/products", Map.of(
                "name", "Garrafa Termica Multi", "reference", "MULTI-01", "basePrice", 45.00,
                "supplierId", supDvr, "categoryId", catDvr
        ), JsonNode.class);
        long prodId = jdbc.queryForObject(
                "select id from catalog_products where owner_company_id = ? and reference = 'MULTI-01'",
                Long.class, companyDvr);
        long variantId = jdbc.queryForObject(
                "select id from catalog_variants where product_id = ? limit 1",
                Long.class, prodId);
        jdbc.update("update catalog_variants set image_url = 'https://cdn.example.test/garrafa.png' where id = ?", variantId);
        call(adminDvr, HttpMethod.POST, "/api/catalog/" + prodId + "/site-proprio/publicar", null, JsonNode.class);

        try {
            byte[] img1Bytes = createPng(48, 48, new Color(220, 40, 40, 255));
            byte[] img2Bytes = createPng(48, 48, new Color(40, 180, 90, 255));
            byte[] composedBytes = createPng(128, 128, new Color(20, 90, 180, 255));

            Map<String, Object> payload = Map.of(
                    "customerName", "Maria Multi",
                    "customerEmail", "maria@cliente.com",
                    "customerPhone", "(11) 98888-1111",
                    "items", List.of(
                            Map.of(
                                    "productId", prodId,
                                    "variantId", variantId,
                                    "quantity", 30,
                                    "customization", Map.of(
                                            "productRotation", 180,
                                            "customizationElements", List.of(
                                                    Map.of("id", "img-1", "type", "IMAGE", "fileName", "logo-principal.png", "posX", 0.4, "posY", 0.35, "scale", 0.32, "rotation", 0.0, "whiteBgMode", "BACKGROUND", "removeWhiteBg", true),
                                                    Map.of("id", "txt-1", "type", "TEXT", "text", "Evento 2026", "posX", 0.5, "posY", 0.55, "fontSize", 0.06, "color", "#FFFFFF", "rotation", 0.0),
                                                    Map.of("id", "img-2", "type", "IMAGE", "fileName", "selo-parceiro.png", "posX", 0.65, "posY", 0.72, "scale", 0.20, "rotation", 12.0, "whiteBgMode", "NONE", "removeWhiteBg", false),
                                                    Map.of("id", "txt-2", "type", "TEXT", "text", "www.evento.com", "posX", 0.5, "posY", 0.85, "fontSize", 0.04, "color", "#111827", "rotation", -4.0)
                                            )
                                    )
                            )
                    )
            );

            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("payload", objectMapper.writeValueAsString(payload));
            body.add("elementImage_0_img-1", new ByteArrayResource(img1Bytes) {
                @Override public String getFilename() { return "logo-principal.png"; }
            });
            body.add("elementImage_0_img-2", new ByteArrayResource(img2Bytes) {
                @Override public String getFilename() { return "selo-parceiro.png"; }
            });
            body.add("composed_0", new ByteArrayResource(composedBytes) {
                @Override public String getFilename() { return "previa-multi.png"; }
            });

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            headers.set("X-Catalog-Domain", "dvr-multi.localhost");

            var submitRes = http.exchange("/api/public/catalog/quotes", HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
            assertThat(submitRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long quoteId = submitRes.getBody().path("quoteId").asLong();

            // Quote detail preserves all 4 elements in exact layer order
            var detailRes = call(adminDvr, HttpMethod.GET, "/api/quotes/" + quoteId, null, JsonNode.class);
            assertThat(detailRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode elements = detailRes.getBody().path("draft").path("items").get(0).path("customizationElements");
            assertThat(elements).hasSize(4);
            assertThat(elements.get(0).path("id").asText()).isEqualTo("img-1");
            assertThat(elements.get(0).path("type").asText()).isEqualTo("IMAGE");
            assertThat(elements.get(0).path("whiteBgMode").asText()).isEqualTo("BACKGROUND");
            assertThat(elements.get(1).path("id").asText()).isEqualTo("txt-1");
            assertThat(elements.get(1).path("type").asText()).isEqualTo("TEXT");
            assertThat(elements.get(2).path("id").asText()).isEqualTo("img-2");
            assertThat(elements.get(2).path("type").asText()).isEqualTo("IMAGE");
            assertThat(elements.get(2).path("whiteBgMode").asText()).isEqualTo("NONE");
            assertThat(elements.get(3).path("id").asText()).isEqualTo("txt-2");

            String img2Url = elements.get(2).path("imageUrl").asText();
            assertThat(img2Url).contains("companies/" + companyDvr + "/");
            assertThat(imageStorageService.isUrlReferencedAnywhere(img2Url)).isTrue();

            // Multi-company isolation on second image
            assertThat(call(adminEmp2, HttpMethod.GET, "/api/images/managed-content?url=" + img2Url, null, byte[].class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);

            // Convert quote to order and verify all elements + order + PDF
            var orderRes = call(adminDvr, HttpMethod.POST, "/api/quotes/" + quoteId + "/create-order", null, JsonNode.class);
            assertThat(orderRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            long orderId = orderRes.getBody().path("id").asLong();
            JsonNode orderElements = orderRes.getBody().path("items").get(0).path("customizationElements");
            assertThat(orderElements).hasSize(4);
            assertThat(orderElements.get(0).path("id").asText()).isEqualTo("img-1");
            assertThat(orderElements.get(1).path("id").asText()).isEqualTo("txt-1");
            assertThat(orderElements.get(2).path("id").asText()).isEqualTo("img-2");
            assertThat(orderElements.get(2).path("imageUrl").asText()).isEqualTo(img2Url);
            assertThat(orderElements.get(2).path("whiteBgMode").asText()).isEqualTo("NONE");
            assertThat(orderElements.get(3).path("id").asText()).isEqualTo("txt-2");

            var pdfRes = call(adminDvr, HttpMethod.GET, "/api/orders/" + orderId + "/pdf", null, byte[].class);
            assertThat(pdfRes.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(new String(pdfRes.getBody(), 0, 5)).isEqualTo("%PDF-");

            // Reject more than 5 images in a single customization
            List<Map<String, Object>> sixImages = List.of(
                    Map.of("id", "i1", "type", "IMAGE"),
                    Map.of("id", "i2", "type", "IMAGE"),
                    Map.of("id", "i3", "type", "IMAGE"),
                    Map.of("id", "i4", "type", "IMAGE"),
                    Map.of("id", "i5", "type", "IMAGE"),
                    Map.of("id", "i6", "type", "IMAGE")
            );
            Map<String, Object> overLimitPayload = Map.of(
                    "customerName", "Maria Limite",
                    "customerEmail", "limite@cliente.com",
                    "customerPhone", "(11) 98888-2222",
                    "items", List.of(Map.of(
                            "productId", prodId,
                            "variantId", variantId,
                            "quantity", 10,
                            "customization", Map.of("customizationElements", sixImages)
                    ))
            );
            MultiValueMap<String, Object> overBody = new LinkedMultiValueMap<>();
            overBody.add("payload", objectMapper.writeValueAsString(overLimitPayload));
            overBody.add("composed_0", new ByteArrayResource(composedBytes) {
                @Override public String getFilename() { return "previa.png"; }
            });
            for (int i = 1; i <= 6; i++) {
                final int idx = i;
                overBody.add("elementImage_0_i" + i, new ByteArrayResource(img1Bytes) {
                    @Override public String getFilename() { return "logo-" + idx + ".png"; }
                });
            }
            var overRes = http.exchange("/api/public/catalog/quotes", HttpMethod.POST, new HttpEntity<>(overBody, headers), JsonNode.class);
            assertThat(overRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        } finally {
            jdbc.update("update companies set public_domain = null where id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from stored_images where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from notifications where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from store_quotes where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from order_items where order_id in (select id from customer_orders where company_id in (?, ?))", companyDvr, companyEmp2);
            jdbc.update("delete from customer_orders where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from customers where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_variants where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_company_products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_variants where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from catalog_products where owner_company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from products where company_id in (?, ?)", companyDvr, companyEmp2);
            jdbc.update("delete from categories where company_id in (?, ?)", companyDvr, companyEmp2);
        }
    }
}
