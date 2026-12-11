package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.exception.InstagramPostProviderException;
import br.com.rafael.brindesmanager.service.ImageStorageService;
import br.com.rafael.brindesmanager.service.InstagramCaptionGeneratorClient;
import br.com.rafael.brindesmanager.service.InstagramImageGeneratorClient;
import br.com.rafael.brindesmanager.service.ObjectStorageClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class InstagramPostIntegrationTest extends CatalogIntegrationSupport {

    @MockitoBean
    ObjectStorageClient objectStorageClient;

    @MockitoBean
    InstagramImageGeneratorClient imageGeneratorClient;

    @MockitoBean
    InstagramCaptionGeneratorClient captionGeneratorClient;

    @Autowired
    ImageStorageService imageStorageService;

    private final List<Long> cleanupCompanies = new ArrayList<>();

    @BeforeEach
    void setUpMocks() throws Exception {
        reset(objectStorageClient, imageGeneratorClient, captionGeneratorClient);

        when(objectStorageClient.isConfigured()).thenReturn(true);
        when(objectStorageClient.putPublicObject(anyString(), any(), anyString()))
                .thenAnswer(inv -> "https://pub-test.r2.dev/" + inv.getArgument(0, String.class));
        doNothing().when(objectStorageClient).deleteObject(anyString());

        byte[] sample4x5 = createJpegBytes(1024, 1280);
        var sampleUsage = new InstagramImageGeneratorClient.TokenUsage(360, 1120, 1480, 110, 250);
        when(imageGeneratorClient.generate(any()))
                .thenReturn(new InstagramImageGeneratorClient.GeneratedImage(
                        sample4x5, "image/jpeg", 1024, 1280, "OPENAI", "gpt-image-2", sampleUsage));
        when(captionGeneratorClient.generateCaption(any()))
                .thenAnswer(inv -> {
                    var req = inv.getArgument(0, InstagramCaptionGeneratorClient.CaptionGenerationRequest.class);
                    return "Brinde perfeito para " + req.scenarioName() + "! Peça seu orçamento com " + req.companyName() + ".";
                });
    }

    @AfterEach
    void cleanup() {
        for (Long companyId : cleanupCompanies) {
            jdbc.update("delete from product_instagram_posts where company_id = ?", companyId);
            jdbc.update("delete from instagram_post_generation_usage where company_id = ?", companyId);
            jdbc.update("delete from instagram_post_scenarios where company_id = ?", companyId);
            jdbc.update("delete from stored_images where company_id = ?", companyId);
        }
        cleanupCompanies.clear();
    }

    @Test
    void fullInstagramPostFlowRespectsQuotaPermissionsIsolationR2LifecycleAndPartialFailure() {
        var companyA = fixture();
        var companyB = fixture();
        cleanupCompanies.add(companyA.company());
        cleanupCompanies.add(companyB.company());

        // Renomear empresa A para validar uso direto de company.name na legenda
        jdbc.update("update companies set name = 'DVR Brindes' where id = ?", companyA.company());

        // Criar produto ER143B na empresa A com foto na galeria + foto repetida + foto exclusiva de variação Azul
        String galleryUrl = "https://cdn.example.test/er143b-main.jpg";
        String azulUrl = "https://cdn.example.test/er143b-azul.jpg";
        long productId = createManualProductWithPhotos(companyA, galleryUrl, azulUrl);

        // Usuário comum (consulta) da Empresa A
        AuthResponse viewerA = TestAuthSupport.seedUserInCompany(
                appUserRepository, passwordEncoder, jwtService,
                companyRepository.findById(companyA.company()).orElseThrow(),
                "Vendedor A", "viewer-a-" + UUID.randomUUID() + "@example.test", "1234", UserRole.USER);

        // 1. Usuário sem permissão de edição é bloqueado em contexto, geração e cenários (403)
        assertThat(call(viewerA, HttpMethod.GET, "/api/products/" + productId + "/instagram-posts/context", null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(viewerA, HttpMethod.GET, "/api/instagram-post-scenarios", null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // Mas pode consultar posts salvos do produto (200)
        assertThat(call(viewerA, HttpMethod.GET, "/api/products/" + productId + "/instagram-posts", null, JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // 2. Contexto retorna fotos deduplicadas (galeria + variação Azul), cenários preservados e cota sem limite temporariamente
        var contextRes = call(companyA.user(), HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts/context", null, JsonNode.class);
        assertThat(contextRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode context = contextRes.getBody();
        assertThat(context.path("companyName").asText()).isEqualTo("DVR Brindes");
        assertThat(context.path("catalogPhotos")).hasSize(2);
        assertThat(context.path("catalogPhotos").get(0).path("url").asText()).isEqualTo(galleryUrl);
        assertThat(context.path("catalogPhotos").get(1).path("url").asText()).isEqualTo(azulUrl);
        assertThat(context.path("catalogPhotos").get(1).path("label").asText()).isEqualTo("Azul");
        assertThat(context.path("scenarios").size()).isGreaterThanOrEqualTo(6);
        assertThat(context.path("quota").path("unlimited").asBoolean()).isTrue();

        // 3. Geração #1 usando caso de aceite ER143B azul + VILA NIMBO: ZERO upload ao R2 e tokens registrados no banco
        String postDescription = "Caneta ER143B azul em diagonal sobre um contrato, chaves ao lado e VILA NIMBO legível no corpo, preservando o azul metálico, o clipe cromado e os dois anéis prateados.";
        var gen1Res = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/generate",
                Map.of("referenceImageUrl", azulUrl, "postDescription", postDescription),
                JsonNode.class);
        assertThat(gen1Res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(gen1Res.getBody().path("captionGenerated").asBoolean()).isTrue();
        assertThat(gen1Res.getBody().path("caption").asText()).contains("DVR Brindes");
        assertThat(gen1Res.getBody().path("quota").path("usedToday").asInt()).isEqualTo(1);
        verify(objectStorageClient, never()).putPublicObject(anyString(), any(), anyString());

        Map<String, Object> usageRow = jdbc.queryForMap("""
                select provider, model, input_tokens, output_tokens, total_tokens, input_text_tokens, input_image_tokens
                from instagram_post_generation_usage
                where company_id = ? and status = 'SUCCEEDED'
                order by id desc limit 1
                """, companyA.company());
        assertThat(usageRow.get("provider")).isEqualTo("OPENAI");
        assertThat(usageRow.get("model")).isEqualTo("gpt-image-2");
        assertThat(usageRow.get("input_tokens")).isEqualTo(360);
        assertThat(usageRow.get("output_tokens")).isEqualTo(1120);
        assertThat(usageRow.get("total_tokens")).isEqualTo(1480);
        assertThat(usageRow.get("input_text_tokens")).isEqualTo(110);
        assertThat(usageRow.get("input_image_tokens")).isEqualTo(250);

        String generatedBase64 = gen1Res.getBody().path("imageBase64").asText();

        // 4. Salvar post explicitamente -> envia ao R2, visível para viewerA, bloqueado para Empresa B
        var saveRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts",
                Map.of(
                        "imageBase64", generatedBase64,
                        "imageContentType", "image/jpeg",
                        "caption", "ER143B azul personalizada para sua empresa. Peça orçamento com DVR Brindes.",
                        "referenceImageUrl", azulUrl,
                        "postDetails", postDescription
                ),
                JsonNode.class);
        assertThat(saveRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long savedPostId = saveRes.getBody().path("id").asLong();
        String savedImageUrl = saveRes.getBody().path("imageUrl").asText();
        verify(objectStorageClient, times(1)).putPublicObject(anyString(), any(), anyString());
        assertThat(imageStorageService.isUrlReferencedAnywhere(savedImageUrl)).isTrue();

        var viewerPostsRes = call(viewerA, HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts", null, JsonNode.class);
        assertThat(viewerPostsRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewerPostsRes.getBody()).hasSize(1);
        assertThat(viewerPostsRes.getBody().get(0).path("scenarioName").asText()).isEqualTo("Post personalizado");

        // Empresa B não consegue ver nem excluir post da Empresa A
        assertThat(call(companyB.user(), HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(viewerA, HttpMethod.DELETE,
                "/api/products/" + productId + "/instagram-posts/" + savedPostId, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 5. Geração #2 com falha no Gemini -> entrega imagem, contabiliza 2 gerações hoje e retorna aviso exato
        doThrow(new IllegalStateException("Gemini timeout")).when(captionGeneratorClient).generateCaption(any());
        var gen2Res = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/generate",
                Map.of("referenceImageUrl", azulUrl, "postDescription", postDescription),
                JsonNode.class);
        assertThat(gen2Res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(gen2Res.getBody().path("captionGenerated").asBoolean()).isFalse();
        assertThat(gen2Res.getBody().path("caption").asText()).isEmpty();
        assertThat(gen2Res.getBody().path("captionWarning").asText())
                .isEqualTo("Não conseguimos gerar a legenda. Você pode escrevê-la aqui.");
        assertThat(gen2Res.getBody().path("quota").path("usedToday").asInt()).isEqualTo(2);

        // 6. Falha na franquia gratuita do provedor -> 429 e NÃO conta geração
        reset(captionGeneratorClient);
        when(imageGeneratorClient.generate(any()))
                .thenThrow(InstagramPostProviderException.freeQuotaExceeded(null));
        var providerExhaustedRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/regenerate-image",
                Map.of("referenceImageUrl", azulUrl, "postDescription", postDescription),
                JsonNode.class);
        assertThat(providerExhaustedRes.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(providerExhaustedRes.getBody().path("messages").get(0).asText()).contains("franquia gratuita");
        verify(captionGeneratorClient, never()).generateCaption(any());

        // 7. Regenerar imagem (Geração #3) e Geração #4 -> permitidas pois limite diário está desativado temporariamente
        byte[] another4x5;
        try {
            another4x5 = createJpegBytes(800, 1000);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        doReturn(new InstagramImageGeneratorClient.GeneratedImage(another4x5, "image/jpeg", 800, 1000))
                .when(imageGeneratorClient).generate(any());

        var regenRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/regenerate-image",
                Map.of("referenceImageUrl", azulUrl, "postDescription", postDescription),
                JsonNode.class);
        assertThat(regenRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(regenRes.getBody().path("quota").path("usedToday").asInt()).isEqualTo(3);
        verify(captionGeneratorClient, never()).generateCaption(any());

        var fourthRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/regenerate-image",
                Map.of("referenceImageUrl", azulUrl, "postDescription", postDescription),
                JsonNode.class);
        assertThat(fourthRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fourthRes.getBody().path("quota").path("usedToday").asInt()).isEqualTo(4);

        // 8. Admin exclui post salvo -> imagem sem outros vínculos é removida do R2 após commit
        assertThat(call(companyA.user(), HttpMethod.DELETE,
                "/api/products/" + productId + "/instagram-posts/" + savedPostId, null, Void.class)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(imageStorageService.isUrlReferencedAnywhere(savedImageUrl)).isFalse();
        verify(objectStorageClient, times(1)).deleteObject(anyString());
    }

    private long createManualProductWithPhotos(Fixture company, String galleryUrl, String azulUrl) {
        var catRes = call(company.user(), HttpMethod.POST, "/api/categories",
                Map.of("name", "Canecas-" + UUID.randomUUID().toString().substring(0, 6)), JsonNode.class);
        assertThat(catRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long categoryId = catRes.getBody().path("id").asLong();
        long supplierId = manualSupplier(company.token());

        Map<String, Object> body = Map.of(
                "reference", "ER143B-" + UUID.randomUUID().toString().substring(0, 6),
                "name", "Garrafa Térmica ER143B",
                "description", "Garrafa térmica inox com parede dupla.",
                "categoryId", categoryId,
                "supplierId", supplierId,
                "salePrice", 89.90,
                "sourcePrice", 45.00,
                "imageUrls", List.of(galleryUrl),
                "variants", List.of(
                        Map.of(
                                "reference", "ER143B-AZUL-" + UUID.randomUUID().toString().substring(0, 4),
                                "color", "Azul",
                                "stock", 50,
                                "imageUrls", List.of(galleryUrl, azulUrl)
                        )
                )
        );
        var res = call(company.user(), HttpMethod.POST, "/api/products/editor", body, JsonNode.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody().path("id").asLong();
    }

    private byte[] createJpegBytes(int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(230, 120, 160));
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }
}
