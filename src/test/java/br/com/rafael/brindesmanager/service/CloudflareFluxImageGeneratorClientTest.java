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
                .contains("Foto publicitária realista vertical 4:5 para Instagram centrada no brinde da foto de referência")
                .contains("Garrafa Térmica ER143B (cor/variação: Rosa)")
                .contains("produto inteiro, nítido e em escala real, preservando fielmente sua cor, forma e acabamento")
                .contains("Destaque o brinde pelo enquadramento e pela iluminação")
                .contains("personalizado com o nome e/ou logo discreto de uma empresa fictícia")
                .contains("Use o segmento escolhido apenas para definir a ambientação e os acessórios")
                .contains("Por padrão, componha a cena sem pessoas e sem mãos")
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
                .contains("Foto publicitária realista vertical 4:5 para Instagram centrada no brinde da foto de referência")
                .contains("Caneta Metálica Executiva.")
                .contains("produto inteiro, nítido e em escala real")
                .contains("personalizado com o nome e/ou logo discreto de uma empresa fictícia")
                .contains("Por padrão, componha a cena sem pessoas e sem mãos");
    }
}
