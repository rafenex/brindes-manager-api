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
    private final HttpClient httpClient;

    public CloudflareFluxImageGeneratorClient(InstagramPostProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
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
        byte[] multipartBody = buildMultipartBody(boundary, prompt, referenceBytes);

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

        byte[] imageBytes = extractImageBytes(response.body(), responseContentType);
        String detectedContentType = detectContentType(imageBytes, responseContentType);
        int width = TARGET_WIDTH;
        int height = TARGET_HEIGHT;
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (decoded != null) {
                width = decoded.getWidth();
                height = decoded.getHeight();
            }
        } catch (IOException ignored) {
            // Mantém dimensões alvo 4:5 caso ImageIO não decodifique metadados
        }

        return new GeneratedImage(imageBytes, detectedContentType, width, height);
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

    private byte[] buildMultipartBody(String boundary, String prompt, byte[] referenceImageBytes) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeFormField(out, boundary, "prompt", prompt);
            writeFormField(out, boundary, "width", String.valueOf(TARGET_WIDTH));
            writeFormField(out, boundary, "height", String.valueOf(TARGET_HEIGHT));
            writeFileField(out, boundary, "input_image_0", "reference.jpg", "image/jpeg", referenceImageBytes);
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
        sb.append("Fotografia publicitária realista vertical 4:5 para Instagram, com iluminação natural. ");
        sb.append("O produto da foto de referência selecionada é o brinde entregue e o foco principal absoluto da propaganda: ");
        sb.append(request.productName());
        if (request.selectedVariantLabel() != null && !request.selectedVariantLabel().isBlank()
                && !"Galeria principal".equalsIgnoreCase(request.selectedVariantLabel())) {
            sb.append(" (cor/variação: ").append(request.selectedVariantLabel()).append(")");
        }
        sb.append(". ");
        sb.append("Mostre o produto inteiro, nítido e em primeiro plano, em tamanho suficiente para reconhecer claramente o modelo no feed do Instagram. ");
        sb.append("Preserve fielmente o formato, a cor, a proporção, o acabamento e todos os detalhes da foto de referência. ");
        sb.append("Mantenha mãos, dedos, roupas, chaves, embalagens e outros acessórios totalmente fora da frente do produto, sem cobrir nem obstruir nenhuma parte dele. ");
        sb.append("Use as pessoas e o ambiente apenas para dar contexto natural à entrega do brinde, em plano de apoio com leve profundidade de campo. ");
        sb.append("Cenário (").append(request.scenarioName()).append("): ").append(request.scenarioDescription()).append(" ");
        if (request.defaultScenario()) {
            sb.append("Use uma empresa fictícia discreta na ambientação quando aplicável, sem inserir marcas reais de terceiros nem textos grandes sobrepostos na foto. ");
        }
        if (request.postDetails() != null && !request.postDetails().isBlank()) {
            sb.append("Detalhes adicionais para esta imagem: ").append(request.postDetails().trim()).append(". ");
        }
        sb.append("Composição limpa, elegante e pronta para publicação no Instagram, sem marcas d'água.");
        return sb.toString();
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
