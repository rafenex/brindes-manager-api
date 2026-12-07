package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CloudflareFluxImageGeneratorClientTest {

    @Test
    void basePromptEmphasizesProductAsHeroInForegroundForDefaultAndCustomScenarios() {
        CloudflareFluxImageGeneratorClient client =
                new CloudflareFluxImageGeneratorClient(new InstagramPostProperties(), new ObjectMapper());

        String defaultPrompt = client.buildPrompt(new InstagramImageGeneratorClient.ImageGenerationRequest(
                "Garrafa Térmica ER143B",
                "ER143B",
                "Garrafa inox com parede dupla",
                "Rosa",
                "https://cdn.example.test/er143b-rosa.jpg",
                "Imobiliária · Entrega de chaves",
                "Corretora presenteia a cliente na entrega das chaves.",
                true,
                "Iluminação suave da manhã"
        ));

        assertThat(defaultPrompt)
                .contains("brinde entregue e o foco principal absoluto da propaganda")
                .contains("Garrafa Térmica ER143B (cor/variação: Rosa)")
                .contains("produto inteiro, nítido e em primeiro plano")
                .contains("reconhecer claramente o modelo no feed")
                .contains("Preserve fielmente o formato, a cor, a proporção, o acabamento e todos os detalhes da foto de referência")
                .contains("fora da frente do produto, sem cobrir nem obstruir")
                .contains("pessoas e o ambiente apenas para dar contexto natural à entrega")
                .contains("empresa fictícia discreta")
                .contains("Iluminação suave da manhã");

        String customPrompt = client.buildPrompt(new InstagramImageGeneratorClient.ImageGenerationRequest(
                "Caneta Metálica Executiva",
                "CAN-001",
                null,
                "Galeria principal",
                "https://cdn.example.test/can-001.jpg",
                "Clínica · Kit Paciente",
                "Recepcionista entrega o brinde ao paciente.",
                false,
                null
        ));

        assertThat(customPrompt)
                .contains("brinde entregue e o foco principal absoluto da propaganda")
                .contains("Caneta Metálica Executiva.")
                .contains("produto inteiro, nítido e em primeiro plano")
                .contains("fora da frente do produto, sem cobrir nem obstruir")
                .contains("pessoas e o ambiente apenas para dar contexto natural à entrega")
                .doesNotContain("empresa fictícia discreta");
    }
}
