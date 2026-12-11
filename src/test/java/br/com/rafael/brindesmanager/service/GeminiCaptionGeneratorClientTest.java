package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GeminiCaptionGeneratorClientTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    void usesDefaultGemini35FlashLiteModelAndBuildsPenPromptInIsolation() throws IOException {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedQuery = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/", exchange -> {
            capturedPath.set(exchange.getRequestURI().getPath());
            capturedQuery.set(exchange.getRequestURI().getRawQuery());
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            String responseJson = """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              {
                                "text": "Na entrega das chaves, uma caneta metálica personalizada transforma o momento em lembrança marcante. Peça seu orçamento com DVR Brindes! #brindescorporativos #canetapersonalizada #imobiliaria"
                              }
                            ]
                          }
                        }
                      ]
                    }
                    """;
            byte[] bytes = responseJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        InstagramPostProperties properties = new InstagramPostProperties();
        assertThat(properties.getGemini().getModel()).isEqualTo("gemini-3.5-flash-lite");

        properties.getGemini().setApiKey("dummy-gemini-key");
        properties.getGemini().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta");

        GeminiCaptionGeneratorClient client = new GeminiCaptionGeneratorClient(properties, new ObjectMapper());
        String caption = client.generateCaption(new InstagramCaptionGeneratorClient.CaptionGenerationRequest(
                "DVR Brindes",
                "Caneta Metálica Executiva",
                "CAN-001",
                "Caneta metálica esferográfica com acabamento fosco e gravação a laser.",
                "Azul",
                "Imobiliária · Entrega de chaves",
                "Corretora presenteia a cliente na entrega das chaves de um imóvel novo.",
                true,
                "Destacar gravação a laser elegante."
        ));

        assertThat(capturedPath.get()).isEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent");
        assertThat(capturedQuery.get()).isEqualTo("key=dummy-gemini-key");
        assertThat(capturedBody.get())
                .contains("Caneta Metálica Executiva")
                .contains("CAN-001")
                .contains("Azul")
                .contains("DVR Brindes")
                .contains("Destacar gravação a laser elegante.")
                .contains("máximo 300 caracteres")
                .contains("voz da empresa de brindes")
                .contains("Comece diretamente pelo produto e pela personalização")
                .contains("Evite histórias sobre pessoas, momentos emocionais")
                .contains("NÃO diga nem dê a entender que o logo ou a gravação aparece aplicado na imagem");
        assertThat(caption)
                .contains("caneta metálica personalizada")
                .contains("DVR Brindes");
    }

    @Test
    void failsCleanlyWhenGeminiReturnsHttpError() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/", exchange -> {
            byte[] bytes = "{\"error\":{\"code\":429,\"message\":\"Quota exceeded\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        InstagramPostProperties properties = new InstagramPostProperties();
        properties.getGemini().setApiKey("dummy-gemini-key");
        properties.getGemini().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta");

        GeminiCaptionGeneratorClient client = new GeminiCaptionGeneratorClient(properties, new ObjectMapper());
        assertThatThrownBy(() -> client.generateCaption(new InstagramCaptionGeneratorClient.CaptionGenerationRequest(
                "DVR Brindes",
                "Caneta Metálica Executiva",
                "CAN-001",
                null,
                null,
                "RH · Boas-vindas de colaborador",
                "Kit de boas-vindas corporativo.",
                true,
                null
        )))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 429");
    }
}
