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

    private String buildPrompt(CaptionGenerationRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append("Você é um especialista em marketing de brindes corporativos no Brasil. ");
        sb.append("Escreva UMA legenda pronta para publicação manual no Instagram, em português do Brasil, envolvente, natural e direta (sem aspas em volta e sem explicações extras).\n\n");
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
        sb.append("\nCenário da publicação:\n");
        sb.append("- Nome do cenário: ").append(request.scenarioName()).append("\n");
        sb.append("- Descrição da cena: ").append(request.scenarioDescription()).append("\n");
        if (request.defaultScenario()) {
            sb.append("- Use apenas contexto de empresa fictícia na história/cena, sem citar marcas reais de terceiros.\n");
        }
        if (request.postDetails() != null && !request.postDetails().isBlank()) {
            sb.append("- Detalhes adicionais para este post: ").append(request.postDetails().trim()).append("\n");
        }
        sb.append("\nRegras obrigatórias:\n");
        sb.append("- Encerre com um convite claro para pedir orçamento com ").append(request.companyName()).append(".\n");
        sb.append("- Inclua de 3 a 5 hashtags relevantes em português no final.\n");
        sb.append("- Mantenha o texto conciso (máximo ~120 palavras) e pronto para copiar e colar.");
        return sb.toString();
    }

    private String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
