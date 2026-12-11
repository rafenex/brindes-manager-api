package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
public class GeminiCaptionGeneratorClient implements InstagramCaptionGeneratorClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiCaptionGeneratorClient.class);

    private final InstagramPostProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GeminiCaptionGeneratorClient(InstagramPostProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String generateCaption(CaptionGenerationRequest request) {
        var gemini = properties.getGemini();
        if (gemini.getApiKey() == null || gemini.getApiKey().isBlank()) {
            throw new IllegalStateException("Chave da API Gemini não configurada.");
        }

        String endpoint = trimTrailingSlash(gemini.getBaseUrl())
                + "/models/" + gemini.getModel().trim()
                + ":generateContent?key=" + gemini.getApiKey().trim();

        Map<String, Object> payload = Map.of(
                "contents", List.of(
                        Map.of("parts", List.of(Map.of("text", buildPrompt(request))))
                )
        );

        try {
            String json = objectMapper.writeValueAsString(payload);
            HttpRequest httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(10, gemini.getTimeoutSeconds())))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Gemini API returned HTTP {}", response.statusCode());
                throw new IllegalStateException("Falha ao gerar legenda no Gemini (HTTP " + response.statusCode() + ").");
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode candidates = root.path("candidates");
            if (candidates.isArray() && !candidates.isEmpty()) {
                JsonNode parts = candidates.get(0).path("content").path("parts");
                if (parts.isArray() && !parts.isEmpty()) {
                    String text = parts.get(0).path("text").asText("").trim();
                    if (!text.isBlank()) {
                        return text;
                    }
                }
            }
            throw new IllegalStateException("Gemini retornou uma legenda vazia.");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Geração de legenda interrompida.", ex);
        } catch (IOException ex) {
            log.warn("Gemini request failed: {}", ex.getMessage());
            throw new IllegalStateException("Erro de comunicação com o Gemini.", ex);
        }
    }

    String buildPrompt(CaptionGenerationRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append("Você escreve na voz de ").append(request.companyName())
                .append(", uma empresa fornecedora de brindes personalizados no Brasil. ");
        sb.append("Escreva UMA legenda curta para publicação manual no Instagram, em português do Brasil, pronta para copiar e colar (sem aspas em volta e sem explicações extras).\n\n");
        sb.append("Dados do produto:\n");
        sb.append("- Produto: ").append(request.productName()).append("\n");
        if (request.productReference() != null && !request.productReference().isBlank()) {
            sb.append("- Referência: ").append(request.productReference()).append("\n");
        }
        if (request.selectedVariantLabel() != null && !request.selectedVariantLabel().isBlank()
                && !"Galeria principal".equalsIgnoreCase(request.selectedVariantLabel())) {
            sb.append("- Cor/Variação em destaque: ").append(request.selectedVariantLabel()).append("\n");
        }
        if (request.productDescription() != null && !request.productDescription().isBlank()) {
            String desc = request.productDescription().replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            if (desc.length() > 300) {
                desc = desc.substring(0, 300) + "...";
            }
            sb.append("- Descrição: ").append(desc).append("\n");
        }
        sb.append("\nContexto / descrição do post:\n");
        if (request.postDetails() != null && !request.postDetails().isBlank()) {
            sb.append("- Descrição informada: ").append(request.postDetails().trim()).append("\n");
        }
        if (request.scenarioDescription() != null && !request.scenarioDescription().isBlank()) {
            sb.append("- Aplicação sugerida: ").append(request.scenarioDescription().trim()).append("\n");
        }
        sb.append("\nRegras obrigatórias:\n");
        sb.append("- Limite rigoroso: a legenda inteira deve ser curta e ter no máximo 300 caracteres.\n");
        sb.append("- Escreva sempre na voz da empresa de brindes (").append(request.companyName()).append("), oferecendo brindes personalizados para empresas.\n");
        sb.append("- Comece diretamente pelo produto e pela personalização com a marca do cliente.\n");
        sb.append("- Use o contexto descrito apenas para indicar a aplicação comercial do brinde.\n");
        sb.append("- Evite histórias sobre pessoas, momentos emocionais e frases que façam parecer que somos a empresa retratada na cena.\n");
        if (request.logoAppliedOnImage()) {
            sb.append("- A personalização foi aplicada na imagem e pode ser mencionada como visível na arte.\n");
        } else {
            sb.append("- Se a descrição mencionar logo, marca ou gravação no item, você pode oferecer a personalização do brinde com a marca do cliente, mas NÃO diga nem dê a entender que o logo ou a gravação aparece aplicado na imagem.\n");
        }
        sb.append("- Não cite marcas reais de terceiros.\n");
        sb.append("- Termine com um convite direto para pedir orçamento com ").append(request.companyName()).append(".");
        return sb.toString();
    }

    private String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
