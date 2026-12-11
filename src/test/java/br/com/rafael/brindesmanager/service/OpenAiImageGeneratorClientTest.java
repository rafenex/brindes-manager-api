package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import br.com.rafael.brindesmanager.exception.InstagramPostProviderException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiImageGeneratorClientTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    void sendsMultipartEditToGptImage2WithEr143bBlueReferenceAndParsesTokenUsage() throws Exception {
        byte[] er143bCatalogPhoto = createJpegBytes(400, 400, new Color(20, 82, 195));
        byte[] generatedScene4x5 = createJpegBytes(1024, 1280, new Color(30, 90, 190));
        String generatedBase64 = Base64.getEncoder().encodeToString(generatedScene4x5);

        AtomicReference<String> capturedAuth = new AtomicReference<>();
        AtomicReference<String> capturedContentType = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/catalog/er143b-azul.jpg", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "image/jpeg");
            exchange.sendResponseHeaders(200, er143bCatalogPhoto.length);
            exchange.getResponseBody().write(er143bCatalogPhoto);
            exchange.close();
        });
        server.createContext("/v1/images/edits", exchange -> {
            capturedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));

            String responseJson = """
                    {
                      "created": 1765065000,
                      "data": [
                        { "b64_json": "%s" }
                      ],
                      "usage": {
                        "total_tokens": 1480,
                        "input_tokens": 360,
                        "output_tokens": 1120,
                        "input_tokens_details": {
                          "text_tokens": 110,
                          "image_tokens": 250
                        }
                      }
                    }
                    """.formatted(generatedBase64);
            byte[] responseBytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, responseBytes.length);
            exchange.getResponseBody().write(responseBytes);
            exchange.close();
        });
        server.start();

        int port = server.getAddress().getPort();
        InstagramPostProperties properties = new InstagramPostProperties();
        properties.getOpenai().setApiKey("sk-test-never-logged");
        properties.getOpenai().setBaseUrl("http://127.0.0.1:" + port + "/v1");

        OpenAiImageGeneratorClient client = new OpenAiImageGeneratorClient(properties, new ObjectMapper());
        InstagramImageGeneratorClient.GeneratedImage result = client.generate(
                new InstagramImageGeneratorClient.ImageGenerationRequest(
                        "Caneta Metálica ER143B",
                        "ER143B",
                        "Caneta metálica azul com clipe cromado e dois anéis prateados.",
                        "Azul",
                        "http://127.0.0.1:" + port + "/catalog/er143b-azul.jpg",
                        "Post personalizado",
                        null,
                        false,
                        "Caneta ER143B azul em diagonal sobre um contrato, chaves ao lado e VILA NIMBO legível no corpo, preservando o azul metálico, o clipe cromado e os dois anéis prateados."
                )
        );

        assertThat(capturedAuth.get()).isEqualTo("Bearer sk-test-never-logged");
        assertThat(capturedContentType.get()).startsWith("multipart/form-data; boundary=");
        assertThat(capturedBody.get())
                .contains("name=\"model\"\r\n\r\ngpt-image-2")
                .contains("name=\"size\"\r\n\r\n1024x1280")
                .contains("name=\"quality\"\r\n\r\nmedium")
                .contains("name=\"n\"\r\n\r\n1")
                .contains("name=\"image\"; filename=\"product.jpg\"")
                .contains("preservar formato, propor")
                .contains("Quando o usu")
                .contains("fisicamente plaus")
                .contains("sombra de contato coerente")
                .contains("Caneta")
                .contains("ER143B")
                .contains("VILA NIMBO");

        assertThat(result.width()).isEqualTo(1024);
        assertThat(result.height()).isEqualTo(1280);
        assertThat(result.provider()).isEqualTo("OPENAI");
        assertThat(result.model()).isEqualTo("gpt-image-2");
        assertThat(result.tokenUsage()).isNotNull();
        assertThat(result.tokenUsage().inputTokens()).isEqualTo(360);
        assertThat(result.tokenUsage().outputTokens()).isEqualTo(1120);
        assertThat(result.tokenUsage().totalTokens()).isEqualTo(1480);
        assertThat(result.tokenUsage().inputTextTokens()).isEqualTo(110);
        assertThat(result.tokenUsage().inputImageTokens()).isEqualTo(250);
    }

    @Test
    void combinesFixedPhotographyInstructionsWithShortOpenEndedDescriptionForEr143bBlue() {
        OpenAiImageGeneratorClient client = new OpenAiImageGeneratorClient(new InstagramPostProperties(), new ObjectMapper());

        String shortDescriptionPrompt = client.buildPrompt(new InstagramImageGeneratorClient.ImageGenerationRequest(
                "Caneta Metálica ER143B",
                "ER143B",
                "Caneta metálica azul com clipe cromado e dois anéis prateados.",
                "Azul",
                "https://cdn.example.test/er143b-azul.jpg",
                "Post personalizado",
                null,
                false,
                "Gere uma imagem dessa caneta com gravação de um logo e nome de uma empresa fake"
        ));

        assertThat(shortDescriptionPrompt)
                .contains("Gere uma foto publicitária 4:5 (1024x1280) de um brinde personalizado em uma cena realista.")
                .contains("Use a foto do catálogo como referência para preservar formato, proporções, cor, material e detalhes do produto.")
                .contains("Aplique a gravação na superfície do produto, com escala, perspectiva e acabamento compatíveis com o material.")
                .contains("Quando o usuário pedir uma marca fictícia, crie uma.")
                .contains("Posicione o produto de modo fisicamente plausível, com apoio ou sustentação compatível com a cena.")
                .contains("Para uma caneta sobre uma mesa, por exemplo, mostre o corpo apoiado e uma sombra de contato coerente.")
                .contains("Quando o usuário indicar uma cena, siga essa direção.")
                .contains("Quando deixar o cenário em aberto, escolha um contexto de uso natural que valorize o produto e deixe a gravação legível.")
                .contains("Caneta Metálica ER143B (referência ER143B) - cor/variação: Azul")
                .contains("Gere uma imagem dessa caneta com gravação de um logo e nome de uma empresa fake");
    }

    @Test
    void returnsClearErrorWithoutExposingApiKeyWhenOpenAiFails() throws Exception {
        byte[] er143bCatalogPhoto = createJpegBytes(200, 200, new Color(20, 82, 195));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/catalog/er143b-azul.jpg", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "image/jpeg");
            exchange.sendResponseHeaders(200, er143bCatalogPhoto.length);
            exchange.getResponseBody().write(er143bCatalogPhoto);
            exchange.close();
        });
        server.createContext("/v1/images/edits", exchange -> {
            byte[] err = "{\"error\":{\"message\":\"Rate limit reached\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
        });
        server.start();

        int port = server.getAddress().getPort();
        InstagramPostProperties properties = new InstagramPostProperties();
        properties.getOpenai().setApiKey("sk-secret-key-xyz");
        properties.getOpenai().setBaseUrl("http://127.0.0.1:" + port + "/v1");

        OpenAiImageGeneratorClient client = new OpenAiImageGeneratorClient(properties, new ObjectMapper());
        assertThatThrownBy(() -> client.generate(
                new InstagramImageGeneratorClient.ImageGenerationRequest(
                        "Caneta Metálica ER143B",
                        "ER143B",
                        null,
                        "Azul",
                        "http://127.0.0.1:" + port + "/catalog/er143b-azul.jpg",
                        "Post personalizado",
                        null,
                        false,
                        "Caneta em diagonal sobre contrato com VILA NIMBO"
                )
        ))
                .isInstanceOf(InstagramPostProviderException.class)
                .satisfies(ex -> {
                    InstagramPostProviderException ipe = (InstagramPostProviderException) ex;
                    assertThat(ipe.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(ipe.getReason()).doesNotContain("sk-secret-key-xyz");
                });
    }

    private byte[] createJpegBytes(int width, int height, Color color) throws IOException {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }
}
