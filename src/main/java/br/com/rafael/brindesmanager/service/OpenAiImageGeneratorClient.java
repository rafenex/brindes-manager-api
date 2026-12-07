package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import br.com.rafael.brindesmanager.exception.InstagramPostProviderException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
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
public class OpenAiImageGeneratorClient implements InstagramImageGeneratorClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiImageGeneratorClient.class);
    private static final String PROVIDER_NAME = "OPENAI";
    private static final int DEFAULT_WIDTH = 1024;
    private static final int DEFAULT_HEIGHT = 1280;

    private final InstagramPostProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiImageGeneratorClient(InstagramPostProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public GeneratedImage generate(ImageGenerationRequest request) {
        var openai = properties.getOpenai();
        if (openai.getApiKey() == null || openai.getApiKey().isBlank()) {
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_NOT_CONFIGURED",
                    "A integração de geração de imagens (OpenAI) não está configurada neste ambiente."
            );
        }

        DownloadedImage reference = downloadReferenceImage(request.referenceImageUrl());
        String model = nonBlankOrDefault(openai.getModel(), "gpt-image-2");
        String size = nonBlankOrDefault(openai.getSize(), "1024x1280");
        String quality = nonBlankOrDefault(openai.getQuality(), "medium");
        String prompt = buildPrompt(request);

        String boundary = "----BrindesManagerOpenAI" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipartBody = buildMultipartBody(boundary, model, size, quality, prompt, reference);

        String endpoint = trimTrailingSlash(openai.getBaseUrl()) + "/images/edits";
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(Math.max(30, openai.getTimeoutSeconds())))
                .header("Authorization", "Bearer " + openai.getApiKey().trim())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_INTERRUPTED",
                    "A geração da imagem foi interrompida. Tente novamente."
            );
        } catch (IOException ex) {
            log.warn("OpenAI image edit request failed: {}", ex.getMessage());
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_NETWORK_ERROR",
                    "Não foi possível conectar ao serviço de geração de imagens no momento. Tente novamente."
            );
        }

        int status = response.statusCode();
        if (status == 429) {
            throw new InstagramPostProviderException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "OPENAI_RATE_OR_QUOTA_LIMIT",
                    "Limite de uso ou cota da API de imagens atingido no momento. Aguarde alguns instantes e tente novamente."
            );
        }
        if (status == 401 || status == 403) {
            log.warn("OpenAI image edit returned HTTP {}", status);
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_AUTH_ERROR",
                    "Não foi possível autenticar no serviço de geração de imagens. Verifique a configuração da chave."
            );
        }
        if (status >= 400) {
            log.warn("OpenAI image edit returned HTTP {}: {}", status, abbreviate(response.body()));
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_HTTP_" + status,
                    "Não foi possível gerar a imagem no momento. Tente novamente em instantes."
            );
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(response.body());
        } catch (Exception ex) {
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_PARSE_ERROR",
                    "Não foi possível processar a resposta do serviço de geração de imagens."
            );
        }

        byte[] imageBytes = extractImageBytes(root);
        TokenUsage tokenUsage = extractTokenUsage(root);
        if (tokenUsage != null) {
            log.info(
                    "OpenAI image generated: model={}, size={}, quality={}, input_tokens={}, output_tokens={}, total_tokens={}, input_text_tokens={}, input_image_tokens={}",
                    model, size, quality,
                    tokenUsage.inputTokens(), tokenUsage.outputTokens(), tokenUsage.totalTokens(),
                    tokenUsage.inputTextTokens(), tokenUsage.inputImageTokens()
            );
        }

        String contentType = detectContentType(imageBytes);
        int width = DEFAULT_WIDTH;
        int height = DEFAULT_HEIGHT;
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (decoded != null) {
                width = decoded.getWidth();
                height = decoded.getHeight();
            }
        } catch (IOException ignored) {
            // Mantém dimensões alvo 1024x1280 caso ImageIO não decodifique metadados
        }

        return new GeneratedImage(imageBytes, contentType, width, height, PROVIDER_NAME, model, tokenUsage);
    }

    String buildPrompt(ImageGenerationRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append("Gere uma foto publicitária 4:5 (1024x1280) de um brinde personalizado em uma cena realista. ")
                .append("Use a foto do catálogo como referência para preservar formato, proporções, cor, material e detalhes do produto.\n");
        sb.append("Aplique a gravação na superfície do produto, com escala, perspectiva e acabamento compatíveis com o material. ")
                .append("Respeite o texto e a marca informados. Quando o usuário pedir uma marca fictícia, crie uma.\n");
        sb.append("Posicione o produto de modo fisicamente plausível, com apoio ou sustentação compatível com a cena. ")
                .append("Para uma caneta sobre uma mesa, por exemplo, mostre o corpo apoiado e uma sombra de contato coerente.\n");
        sb.append("Quando o usuário indicar uma cena, siga essa direção. ")
                .append("Quando deixar o cenário em aberto, escolha um contexto de uso natural que valorize o produto e deixe a gravação legível.\n\n");

        sb.append("Produto selecionado: ").append(request.productName());
        if (request.productReference() != null && !request.productReference().isBlank()) {
            sb.append(" (referência ").append(request.productReference().trim()).append(")");
        }
        if (request.selectedVariantLabel() != null && !request.selectedVariantLabel().isBlank()
                && !"Galeria principal".equalsIgnoreCase(request.selectedVariantLabel())) {
            sb.append(" - cor/variação: ").append(request.selectedVariantLabel().trim());
        }
        sb.append(".\n");

        String sceneDescription = resolveSceneDescription(request);
        if (sceneDescription != null) {
            sb.append("Descrição do usuário: ").append(sceneDescription).append("\n");
        }
        sb.append("Composição limpa, iluminação natural e pronta para Instagram, sem marcas d'água nem textos promocionais sobrepostos fora do produto.");
        return sb.toString();
    }

    private String resolveSceneDescription(ImageGenerationRequest request) {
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

    private DownloadedImage downloadReferenceImage(String imageUrl) {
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
            byte[] bytes = resp.body();
            String contentType = detectContentType(bytes);
            String filename = switch (contentType) {
                case "image/png" -> "product.png";
                case "image/webp" -> "product.webp";
                default -> "product.jpg";
            };
            return new DownloadedImage(bytes, contentType, filename);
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

    private byte[] buildMultipartBody(
            String boundary,
            String model,
            String size,
            String quality,
            String prompt,
            DownloadedImage reference) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeFormField(out, boundary, "model", model);
            writeFormField(out, boundary, "size", size);
            writeFormField(out, boundary, "quality", quality);
            writeFormField(out, boundary, "n", "1");
            writeFormField(out, boundary, "prompt", prompt);
            writeFileField(out, boundary, "image", reference.filename(), reference.contentType(), reference.bytes());
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Erro ao montar requisição multipart para OpenAI Images Edits.", ex);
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

    private byte[] extractImageBytes(JsonNode root) {
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw InstagramPostProviderException.unavailable(
                    "OPENAI_NO_IMAGE",
                    "O serviço de geração de imagens não retornou nenhuma imagem."
            );
        }
        String b64 = data.get(0).path("b64_json").asText("");
        if (!b64.isBlank()) {
            try {
                return Base64.getDecoder().decode(b64);
            } catch (IllegalArgumentException ex) {
                throw InstagramPostProviderException.unavailable(
                        "OPENAI_INVALID_BASE64",
                        "A imagem retornada pela API está em formato inválido."
                );
            }
        }
        String url = data.get(0).path("url").asText("");
        if (!url.isBlank()) {
            return downloadReferenceImage(url).bytes();
        }
        throw InstagramPostProviderException.unavailable(
                "OPENAI_NO_IMAGE",
                "O serviço de geração de imagens não retornou uma imagem válida."
        );
    }

    private TokenUsage extractTokenUsage(JsonNode root) {
        JsonNode usage = root.path("usage");
        if (usage.isMissingNode() || usage.isNull() || !usage.isObject()) {
            return null;
        }
        Integer inputTokens = readNullableInt(usage, "input_tokens");
        Integer outputTokens = readNullableInt(usage, "output_tokens");
        Integer totalTokens = readNullableInt(usage, "total_tokens");
        JsonNode details = usage.path("input_tokens_details");
        Integer inputTextTokens = readNullableInt(details, "text_tokens");
        Integer inputImageTokens = readNullableInt(details, "image_tokens");

        if (inputTokens == null && outputTokens == null && totalTokens == null
                && inputTextTokens == null && inputImageTokens == null) {
            return null;
        }
        return new TokenUsage(inputTokens, outputTokens, totalTokens, inputTextTokens, inputImageTokens);
    }

    private Integer readNullableInt(JsonNode node, String field) {
        if (node == null || node.isMissingNode() || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        return node.get(field).asInt();
    }

    private String detectContentType(byte[] bytes) {
        if (bytes.length >= 4 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return "image/png";
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private String nonBlankOrDefault(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value.trim() : fallback;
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

    private record DownloadedImage(byte[] bytes, String contentType, String filename) {}
}
