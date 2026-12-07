package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import br.com.rafael.brindesmanager.exception.InstagramPostProviderException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

@Component
public class CloudflareFluxImageGeneratorClient implements InstagramImageGeneratorClient {

    private static final Logger log = LoggerFactory.getLogger(CloudflareFluxImageGeneratorClient.class);
    private static final int TARGET_WIDTH = 1024;
    private static final int TARGET_HEIGHT = 1280; // Proporção vertical 4:5

    private final InstagramPostProperties properties;
    private final ObjectMapper objectMapper;
    private final InstagramPostImageComposer imageComposer;
    private final HttpClient httpClient;

    public CloudflareFluxImageGeneratorClient(
            InstagramPostProperties properties,
            ObjectMapper objectMapper,
            InstagramPostImageComposer imageComposer) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.imageComposer = imageComposer;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public GeneratedImage generate(ImageGenerationRequest request) {
        var cf = properties.getCloudflare();
        if (cf.getAccountId() == null || cf.getAccountId().isBlank()
                || cf.getApiToken() == null || cf.getApiToken().isBlank()) {
            throw InstagramPostProviderException.unavailable(
                    "CLOUDFLARE_NOT_CONFIGURED",
                    "A integração de geração de imagens (Cloudflare Workers AI) não está configurada neste ambiente."
            );
        }

        byte[] referenceBytes = downloadReferenceImage(request.referenceImageUrl());
        String prompt = buildPrompt(request);
        String boundary = "----BrindesManagerFlux" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipartBody = buildMultipartBody(boundary, prompt);

        String endpoint = trimTrailingSlash(cf.getBaseUrl())
                + "/accounts/" + cf.getAccountId().trim()
                + "/ai/run/" + cf.getModel().trim();

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(Math.max(15, cf.getTimeoutSeconds())))
                .header("Authorization", "Bearer " + cf.getApiToken().trim())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody))
                .build();

        HttpResponse<byte[]> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw InstagramPostProviderException.unavailable(
                    "CLOUDFLARE_INTERRUPTED",
                    "A geração da imagem foi interrompida. Tente novamente."
            );
        } catch (IOException ex) {
            log.warn("Cloudflare Workers AI request failed: {}", ex.getMessage());
            throw InstagramPostProviderException.unavailable(
                    "CLOUDFLARE_NETWORK_ERROR",
                    "Não foi possível conectar ao provedor de geração de imagens no momento. Tente novamente."
            );
        }

        int status = response.statusCode();
        String responseContentType = response.headers().firstValue("content-type").orElse("");
        if (status == 402 || status == 429) {
            throw InstagramPostProviderException.freeQuotaExceeded(null);
        }
        if (status >= 400) {
            String bodyText = new String(response.body(), StandardCharsets.UTF_8);
            if (isQuotaExhaustedMessage(bodyText)) {
                throw InstagramPostProviderException.freeQuotaExceeded(null);
            }
            log.warn("Cloudflare Workers AI returned HTTP {}: {}", status, abbreviate(bodyText));
            throw InstagramPostProviderException.unavailable(
                    "CLOUDFLARE_HTTP_" + status,
                    "Não foi possível gerar a imagem no momento. Tente novamente em instantes."
            );
        }

        byte[] backgroundBytes = extractImageBytes(response.body(), responseContentType);
        InstagramPostImageComposer.ComposedImage composed = imageComposer.compose(backgroundBytes, referenceBytes);
        return new GeneratedImage(composed.bytes(), composed.contentType(), composed.width(), composed.height());
    }

    private byte[] downloadReferenceImage(String imageUrl) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(imageUrl))
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null || resp.body().length == 0) {
                throw InstagramPostProviderException.unavailable(
                        "REFERENCE_IMAGE_UNAVAILABLE",
                        "Não foi possível carregar a foto selecionada do catálogo para gerar a imagem."
                );
            }
            return resp.body();
        } catch (InstagramPostProviderException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw InstagramPostProviderException.unavailable(
                    "REFERENCE_IMAGE_INTERRUPTED",
                    "O carregamento da foto de referência foi interrompido. Tente novamente."
            );
        } catch (Exception ex) {
            log.warn("Failed to download reference image '{}': {}", imageUrl, ex.getMessage());
            throw InstagramPostProviderException.unavailable(
                    "REFERENCE_IMAGE_UNAVAILABLE",
                    "Não foi possível acessar a foto selecionada do catálogo. Escolha outra foto ou tente novamente."
            );
        }
    }

    private byte[] buildMultipartBody(String boundary, String prompt) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeFormField(out, boundary, "prompt", prompt);
            writeFormField(out, boundary, "width", String.valueOf(TARGET_WIDTH));
            writeFormField(out, boundary, "height", String.valueOf(TARGET_HEIGHT));
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Erro ao montar requisição multipart para geração de imagem.", ex);
        }
    }

    private void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private void writeFileField(ByteArrayOutputStream out, String boundary, String name, String filename,
                                String contentType, byte[] data) throws IOException {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private byte[] extractImageBytes(byte[] body, String contentType) {
        if (body == null || body.length == 0) {
            throw InstagramPostProviderException.unavailable(
                    "CLOUDFLARE_EMPTY_RESPONSE",
                    "O provedor retornou uma resposta vazia ao gerar a imagem."
            );
        }
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("application/json")) {
            try {
                JsonNode root = objectMapper.readTree(body);
                if (root.has("success") && !root.get("success").asBoolean(true)) {
                    String text = root.toString();
                    if (isQuotaExhaustedMessage(text)) {
                        throw InstagramPostProviderException.freeQuotaExceeded(null);
                    }
                    throw InstagramPostProviderException.unavailable(
                            "CLOUDFLARE_UNSUCCESSFUL",
                            "Não foi possível gerar a imagem no momento."
                    );
                }
                String base64 = root.path("result").path("image").asText("");
                if (base64.isBlank()) {
                    base64 = root.path("image").asText("");
                }
                if (base64.isBlank()) {
                    throw InstagramPostProviderException.unavailable(
                            "CLOUDFLARE_NO_IMAGE",
                            "O provedor não retornou uma imagem válida."
                    );
                }
                return Base64.getDecoder().decode(base64);
            } catch (InstagramPostProviderException ex) {
                throw ex;
            } catch (Exception ex) {
                throw InstagramPostProviderException.unavailable(
                        "CLOUDFLARE_PARSE_ERROR",
                        "Não foi possível processar a imagem retornada pelo provedor."
                );
            }
        }
        return body;
    }

    private String detectContentType(byte[] bytes, String headerContentType) {
        if (bytes.length >= 4 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (headerContentType != null && headerContentType.startsWith("image/")) {
            int semi = headerContentType.indexOf(';');
            return semi > 0 ? headerContentType.substring(0, semi).trim() : headerContentType.trim();
        }
        return "image/jpeg";
    }

    private boolean isQuotaExhaustedMessage(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("quota")
                || lower.contains("free tier")
                || lower.contains("neurons")
                || lower.contains("rate limit")
                || lower.contains("daily limit")
                || lower.contains("exceeded")
                || lower.contains("billing")
                || lower.contains("payment");
    }

    String buildPrompt(ImageGenerationRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append("Fotografia publicitária realista vertical 4:5 de FUNDO e ambientação para post de Instagram (still life), com iluminação natural suave e foco limpo. ");
        sb.append("Gere APENAS o cenário/fundo e os acessórios de apoio ao redor. ");
        sb.append("RESERVE um espaço central livre, limpo e bem iluminado na superfície para posicionar posteriormente o brinde real (");
        sb.append(request.productName());
        if (request.selectedVariantLabel() != null && !request.selectedVariantLabel().isBlank()
                && !"Galeria principal".equalsIgnoreCase(request.selectedVariantLabel())) {
            sb.append(" - ").append(request.selectedVariantLabel());
        }
        sb.append("). ");
        sb.append("NÃO inclua, NÃO desenhe e NÃO gere nenhum exemplar do produto/brinde na cena — o espaço central destinado ao produto deve ficar vazio para composição posterior. ");
        sb.append("Por padrão, componha o fundo sem pessoas e sem mãos. ");
        String sceneBrief = resolveSceneBrief(request);
        if (sceneBrief != null) {
            sb.append("Ambientação e acessórios desejados: ").append(sceneBrief).append(". ");
        }
        sb.append("Composição limpa, elegante, realista e pronta para Instagram, sem textos sobrepostos e sem marcas d'água.");
        return sb.toString();
    }

    private String resolveSceneBrief(ImageGenerationRequest request) {
        StringBuilder parts = new StringBuilder();
        if (request.postDetails() != null && !request.postDetails().isBlank()) {
            parts.append(request.postDetails().trim());
        }
        if (request.scenarioDescription() != null && !request.scenarioDescription().isBlank()) {
            if (!parts.isEmpty()) {
                parts.append(" ");
            }
            parts.append(request.scenarioDescription().trim());
        }
        return parts.isEmpty() ? null : parts.toString();
    }

    private String trimTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }
}
