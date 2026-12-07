package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CloudflareFluxImageGeneratorClientTest {

    @Test
    void backgroundPromptReservesSpaceForProductAndAvoidsDuplicateProduct() {
        CloudflareFluxImageGeneratorClient client = new CloudflareFluxImageGeneratorClient(
                new InstagramPostProperties(),
                new ObjectMapper(),
                new InstagramPostImageComposer()
        );

        String prompt = client.buildPrompt(new InstagramImageGeneratorClient.ImageGenerationRequest(
                "Garrafa Térmica ER143B",
                "ER143B",
                "Garrafa térmica inox com parede dupla",
                "Azul",
                "https://cdn.example.test/er143b-azul.jpg",
                "Post personalizado",
                null,
                false,
                "Garrafa azul sobre mesa clara de madeira, com chaves e contrato ao lado."
        ));

        assertThat(prompt)
                .contains("FUNDO e ambientação")
                .contains("Gere APENAS o cenário/fundo")
                .contains("RESERVE um espaço central livre")
                .contains("NÃO inclua, NÃO desenhe e NÃO gere nenhum exemplar do produto/brinde")
                .contains("Garrafa Térmica ER143B - Azul")
                .contains("Garrafa azul sobre mesa clara de madeira, com chaves e contrato ao lado.");
    }
}
