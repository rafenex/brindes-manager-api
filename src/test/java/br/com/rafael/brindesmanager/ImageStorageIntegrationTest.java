package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.service.ImageStorageService;
import br.com.rafael.brindesmanager.service.ObjectStorageClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ImageStorageIntegrationTest extends CatalogIntegrationSupport {

    @MockitoBean
    ObjectStorageClient objectStorageClient;

    private final List<Long> cleanupCompanies = new ArrayList<>();

    @BeforeEach
    void setupR2Mock() {
        reset(objectStorageClient);
        when(objectStorageClient.isConfigured()).thenReturn(true);
        when(objectStorageClient.putPublicObject(anyString(), any(), anyString()))
                .thenAnswer(inv -> "https://pub-test.r2.dev/" + inv.getArgument(0, String.class));
        doNothing().when(objectStorageClient).deleteObject(anyString());
    }

    @AfterEach
    void cleanupImages() {
        for (Long companyId : cleanupCompanies) {
            jdbc.update("delete from loja_publication_images where company_id = ?", companyId);
            jdbc.update("delete from loja_publications where company_id = ?", companyId);
            jdbc.update("update companies set logo_url = null where id = ?", companyId);
            jdbc.update("delete from stored_images where company_id = ?", companyId);
        }
    }

    @Test
    void validatesOptimizesResizesEnforcesIsolationQuotaAndSafePostCommitDeletion() throws Exception {
        var companyA = fixture();
        var companyB = fixture();
        cleanupCompanies.add(companyA.company());
        cleanupCompanies.add(companyB.company());

        // Unauthenticated -> 401; USER -> 403
        assertThat(call(null, HttpMethod.GET, "/api/images/usage", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        AuthResponse regularUserB = TestAuthSupport.seedUserInCompany(
                appUserRepository, passwordEncoder, jwtService,
                companyRepository.findById(companyB.company()).orElseThrow(),
                "Vendedor", "vendedor-" + java.util.UUID.randomUUID() + "@example.test", "1234", UserRole.USER);
        assertThat(call(regularUserB, HttpMethod.GET, "/api/images/usage", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 1. Spoofed file (text renamed .jpg) -> 400 Bad Request, zero R2 uploads
        var spoofed = uploadMultipart(companyA.token(), "fake.jpg", "image/jpeg",
                "<html>not an image</html>".getBytes(StandardCharsets.UTF_8));
        assertThat(spoofed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(objectStorageClient, never()).putPublicObject(anyString(), any(), anyString());

        // 2. Large JPEG (2400x1200) -> resized proportionally to 1600x800, stored as JPEG
        byte[] largeJpeg = createImageBytes(2400, 1200, "jpg", false);
        var largeRes = uploadMultipart(companyA.token(), "foto-grande.jpg", "image/jpeg", largeJpeg);
        assertThat(largeRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(largeRes.getBody().path("width").asInt()).isEqualTo(1600);
        assertThat(largeRes.getBody().path("height").asInt()).isEqualTo(800);
        assertThat(largeRes.getBody().path("contentType").asText()).isEqualTo("image/jpeg");
        long largeImageId = largeRes.getBody().path("id").asLong();
        String largeImageUrl = largeRes.getBody().path("url").asText();

        // 3. Small transparent PNG (200x100) -> never upscaled, preserves PNG transparency
        byte[] smallPng = createImageBytes(200, 100, "png", true);
        var smallRes = uploadMultipart(companyA.token(), "logo.png", "image/png", smallPng);
        assertThat(smallRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(smallRes.getBody().path("width").asInt()).isEqualTo(200);
        assertThat(smallRes.getBody().path("height").asInt()).isEqualTo(100);
        assertThat(smallRes.getBody().path("contentType").asText()).isEqualTo("image/png");
        long logoImageId = smallRes.getBody().path("id").asLong();
        String logoImageUrl = smallRes.getBody().path("url").asText();

        // 4. Company B cannot delete Company A's image
        assertThat(call(companyB.user(), HttpMethod.DELETE, "/api/images/" + largeImageId, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        // 5. Link logoImageUrl to company A logo -> explicit delete blocked with 409 Conflict
        var logoUpdate = call(companyA.token(), HttpMethod.PUT, "/api/company/me/logo", Map.of("logoUrl", logoImageUrl));
        assertThat(logoUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(logoUpdate.getBody().path("logoUrl").asText()).isEqualTo(logoImageUrl);
        assertThat(call(companyA.user(), HttpMethod.DELETE, "/api/images/" + logoImageId, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        verify(objectStorageClient, never()).deleteObject(anyString());

        // 6. Removing company logo triggers post-commit R2 deletion (0 references left)
        assertThat(call(companyA.token(), HttpMethod.DELETE, "/api/company/me/logo", null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        verify(objectStorageClient, times(1)).deleteObject(contains("companies/" + companyA.company() + "/"));

        // 7. External URL (e.g. XBZ) set as logo and removed -> NEVER calls R2 deleteObject
        reset(objectStorageClient);
        when(objectStorageClient.isConfigured()).thenReturn(true);
        assertThat(call(companyA.token(), HttpMethod.PUT, "/api/company/me/logo",
                Map.of("logoUrl", "https://cdn.xbzbrindes.com.br/img/logo-externo.jpg")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(companyA.token(), HttpMethod.DELETE, "/api/company/me/logo", null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        verify(objectStorageClient, never()).deleteObject(anyString());

        // 8. Image referenced in Loja Integrada publication -> delete blocked with 409 Conflict
        long variantId = createProduct(companyA, "IMG-LI-01", "Caneca R2", new java.math.BigDecimal("10.00"), "Canecas").path("id").asLong();
        long productId = jdbc.queryForObject("select product_id from catalog_variants where id = ?", Long.class, variantId);
        jdbc.update("insert into loja_publications(company_id, product_id, external_id, status) values (?, ?, 777, 'PUBLISHED')",
                companyA.company(), productId);
        jdbc.update("insert into loja_publication_images(company_id, product_id, remote_product_id, url, position) values (?, ?, 777, ?, 0)",
                companyA.company(), productId, largeImageUrl);
        assertThat(call(companyA.user(), HttpMethod.DELETE, "/api/images/" + largeImageId, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        // 9. Global 5 GB preventive storage limit blocks upload
        jdbc.update("update stored_images set size_bytes = ? where id = ?",
                ImageStorageService.DEFAULT_GLOBAL_LIMIT_BYTES, largeImageId);
        var quotaRes = uploadMultipart(companyB.token(), "blocked.jpg", "image/jpeg", createImageBytes(100, 100, "jpg", false));
        assertThat(quotaRes.getStatusCode()).isEqualTo(HttpStatus.INSUFFICIENT_STORAGE);
    }

    private ResponseEntity<JsonNode> uploadMultipart(String token, String filename, String contentType, byte[] bytes) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);

        ByteArrayResource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.parseMediaType(contentType));
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new HttpEntity<>(resource, partHeaders));

        return http.exchange("/api/images/upload", HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private byte[] createImageBytes(int width, int height, String format, boolean transparent) throws Exception {
        BufferedImage image = new BufferedImage(width, height,
                transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        if (transparent) {
            g.setComposite(AlphaComposite.Clear);
            g.fillRect(0, 0, width, height);
            g.setComposite(AlphaComposite.SrcOver);
            g.setColor(new Color(37, 99, 235, 180));
            g.fillRect(10, 10, width - 20, height - 20);
        } else {
            g.setColor(new Color(37, 99, 235));
            g.fillRect(0, 0, width, height);
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }
}
