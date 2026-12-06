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

        byte[] sample4x5 = createJpegBytes(800, 1000);
        when(imageGeneratorClient.generate(any()))
                .thenReturn(new InstagramImageGeneratorClient.GeneratedImage(sample4x5, "image/jpeg", 800, 1000));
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

        // Criar produto na empresa A com foto na galeria + foto repetida + foto exclusiva de variação Rosa
        String galleryUrl = "https://cdn.example.test/er143b-main.jpg";
        String rosaUrl = "https://cdn.example.test/er143b-rosa.jpg";
        long productId = createManualProductWithPhotos(companyA, galleryUrl, rosaUrl);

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

        // 2. Contexto retorna fotos deduplicadas (galeria + variação Rosa), cenários padrão e saldo 3/3
        var contextRes = call(companyA.user(), HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts/context", null, JsonNode.class);
        assertThat(contextRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode context = contextRes.getBody();
        assertThat(context.path("companyName").asText()).isEqualTo("DVR Brindes");
        assertThat(context.path("catalogPhotos")).hasSize(2);
        assertThat(context.path("catalogPhotos").get(0).path("url").asText()).isEqualTo(galleryUrl);
        assertThat(context.path("catalogPhotos").get(1).path("url").asText()).isEqualTo(rosaUrl);
        assertThat(context.path("catalogPhotos").get(1).path("label").asText()).isEqualTo("Rosa");
        assertThat(context.path("scenarios").size()).isGreaterThanOrEqualTo(6);
        assertThat(context.path("quota").path("remainingToday").asInt()).isEqualTo(3);
        assertThat(context.path("quota").path("paidGenerationEnabled").asBoolean()).isFalse();

        long defaultScenarioId = context.path("scenarios").get(0).path("id").asLong();

        // 3. Cenários padrão são somente leitura (403 ao editar/excluir)
        assertThat(call(companyA.user(), HttpMethod.PUT, "/api/instagram-post-scenarios/" + defaultScenarioId,
                Map.of("name", "Editado", "description", "Tentativa de alterar padrão"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(companyA.user(), HttpMethod.DELETE, "/api/instagram-post-scenarios/" + defaultScenarioId,
                null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 4. Criar cenário personalizado na Empresa A -> invisível para Empresa B
        var createdScenarioRes = call(companyA.user(), HttpMethod.POST, "/api/instagram-post-scenarios",
                Map.of("name", "Campanha VIP", "description", "Entrega de brinde em evento corporativo VIP."), JsonNode.class);
        assertThat(createdScenarioRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long customScenarioId = createdScenarioRes.getBody().path("id").asLong();

        assertThat(call(companyB.user(), HttpMethod.DELETE, "/api/instagram-post-scenarios/" + customScenarioId,
                null, String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 5. Geração #1 (sucesso completo): consome 1 cota, legenda menciona DVR Brindes, ZERO upload ao R2
        var gen1Res = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/generate",
                Map.of("referenceImageUrl", rosaUrl, "scenarioId", customScenarioId, "postDetails", "Luz quente"),
                JsonNode.class);
        assertThat(gen1Res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(gen1Res.getBody().path("captionGenerated").asBoolean()).isTrue();
        assertThat(gen1Res.getBody().path("caption").asText()).contains("DVR Brindes");
        assertThat(gen1Res.getBody().path("quota").path("usedToday").asInt()).isEqualTo(1);
        assertThat(gen1Res.getBody().path("quota").path("remainingToday").asInt()).isEqualTo(2);
        verify(objectStorageClient, never()).putPublicObject(anyString(), any(), anyString());

        String generatedBase64 = gen1Res.getBody().path("imageBase64").asText();

        // 6. Salvar post explicitamente -> envia ao R2, não consome cota, visível para viewerA, bloqueado para Empresa B
        var saveRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts",
                Map.of(
                        "imageBase64", generatedBase64,
                        "imageContentType", "image/jpeg",
                        "caption", "Legenda revisada manualmente pela equipe DVR Brindes.",
                        "scenarioId", customScenarioId,
                        "scenarioName", "Campanha VIP",
                        "referenceImageUrl", rosaUrl,
                        "postDetails", "Luz quente"
                ),
                JsonNode.class);
        assertThat(saveRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long savedPostId = saveRes.getBody().path("id").asLong();
        String savedImageUrl = saveRes.getBody().path("imageUrl").asText();
        verify(objectStorageClient, times(1)).putPublicObject(anyString(), any(), anyString());
        assertThat(imageStorageService.isUrlReferencedAnywhere(savedImageUrl)).isTrue();

        // Editar e excluir cenário personalizado não altera o snapshot do post já salvo
        assertThat(call(companyA.user(), HttpMethod.PUT, "/api/instagram-post-scenarios/" + customScenarioId,
                Map.of("name", "Campanha VIP 2", "description", "Descrição atualizada do cenário."), JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(companyA.user(), HttpMethod.DELETE, "/api/instagram-post-scenarios/" + customScenarioId,
                null, Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        var viewerPostsRes = call(viewerA, HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts", null, JsonNode.class);
        assertThat(viewerPostsRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewerPostsRes.getBody()).hasSize(1);
        assertThat(viewerPostsRes.getBody().get(0).path("scenarioName").asText()).isEqualTo("Campanha VIP");

        // Empresa B não consegue ver nem excluir post da Empresa A
        assertThat(call(companyB.user(), HttpMethod.GET,
                "/api/products/" + productId + "/instagram-posts", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(viewerA, HttpMethod.DELETE,
                "/api/products/" + productId + "/instagram-posts/" + savedPostId, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // 7. Geração #2 com falha no Gemini -> entrega imagem, consome 1 cota (2/3) e retorna aviso exato
        doThrow(new IllegalStateException("Gemini timeout")).when(captionGeneratorClient).generateCaption(any());
        var gen2Res = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/generate",
                Map.of("referenceImageUrl", rosaUrl, "scenarioId", defaultScenarioId),
                JsonNode.class);
        assertThat(gen2Res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(gen2Res.getBody().path("captionGenerated").asBoolean()).isFalse();
        assertThat(gen2Res.getBody().path("caption").asText()).isEmpty();
        assertThat(gen2Res.getBody().path("captionWarning").asText())
                .isEqualTo("Não conseguimos gerar a legenda. Você pode escrevê-la aqui.");
        assertThat(gen2Res.getBody().path("quota").path("usedToday").asInt()).isEqualTo(2);

        // 8. Falha na franquia gratuita do provedor -> 429 e NÃO consome cota (continua 2/3)
        reset(captionGeneratorClient);
        when(imageGeneratorClient.generate(any()))
                .thenThrow(InstagramPostProviderException.freeQuotaExceeded(null));
        var providerExhaustedRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/regenerate-image",
                Map.of("referenceImageUrl", rosaUrl, "scenarioId", defaultScenarioId),
                JsonNode.class);
        assertThat(providerExhaustedRes.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(providerExhaustedRes.getBody().path("messages").get(0).asText()).contains("franquia gratuita");
        verify(captionGeneratorClient, never()).generateCaption(any());

        // 9. Regenerar imagem (Geração #3) -> chama SOMENTE imageGeneratorClient, zera cota (3/3)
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
                Map.of("referenceImageUrl", rosaUrl, "scenarioId", defaultScenarioId),
                JsonNode.class);
        assertThat(regenRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(regenRes.getBody().path("quota").path("usedToday").asInt()).isEqualTo(3);
        assertThat(regenRes.getBody().path("quota").path("remainingToday").asInt()).isZero();
        verify(captionGeneratorClient, never()).generateCaption(any());

        // 10. 4ª tentativa no mesmo dia -> 429 (cota diária esgotada)
        var fourthRes = call(companyA.user(), HttpMethod.POST,
                "/api/products/" + productId + "/instagram-posts/generate",
                Map.of("referenceImageUrl", rosaUrl, "scenarioId", defaultScenarioId),
                JsonNode.class);
        assertThat(fourthRes.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(fourthRes.getBody().path("messages").get(0).asText()).contains("Limite diário de 3 imagens");

        // 11. Admin exclui post salvo -> imagem sem outros vínculos é removida do R2 após commit
        assertThat(call(companyA.user(), HttpMethod.DELETE,
                "/api/products/" + productId + "/instagram-posts/" + savedPostId, null, Void.class)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(imageStorageService.isUrlReferencedAnywhere(savedImageUrl)).isFalse();
        verify(objectStorageClient, times(1)).deleteObject(anyString());
    }

    private long createManualProductWithPhotos(Fixture company, String galleryUrl, String rosaUrl) {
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
                                "reference", "ER143B-ROSA-" + UUID.randomUUID().toString().substring(0, 4),
                                "color", "Rosa",
                                "stock", 50,
                                "imageUrls", List.of(galleryUrl, rosaUrl)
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
