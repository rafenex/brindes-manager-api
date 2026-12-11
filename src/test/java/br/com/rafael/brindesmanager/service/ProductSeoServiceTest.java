package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.service.ProductSeoService.Input;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductSeoServiceTest {

    private final ProductSeoService service = new ProductSeoService();

    @Test
    void normalizesAllCapsNameAndMatchesExpectedCommercialTitleAndDescription() {
        var result = service.generate(new Input(
                "12638",
                "CANETA PLÁSTICA TOUCH",
                "",
                "Canetas",
                List.of(),
                null
        ));

        assertThat(result.seoTitle())
                .isEqualTo("Caneta Plástica Touch Personalizada - 12638");
        assertThat(result.seoDescription())
                .isEqualTo("Caneta plástica touch personalizada com a logo da sua empresa. Ideal para brindes corporativos e eventos. Solicite seu orçamento!");
        assertThat(result.seoSlug())
                .isEqualTo("caneta-plastica-touch-12638");
    }

    @Test
    void preservesTechnicalAcronymsAndUnitsAndLowercasesColorsInMetaDescription() {
        var result = service.generate(new Input(
                "04123",
                "CARREGADOR PORTÁTIL 10000MAH USB LED NFC",
                "<p>Carregador portátil com saída USB-C e luz LED indicadora.</p>",
                "Tecnologia",
                List.of("PRETO", "Azul Marinho", "VERMELHO"),
                null
        ));

        assertThat(result.seoTitle())
                .hasSizeLessThanOrEqualTo(70)
                .contains("10000mAh")
                .contains("USB")
                .contains("LED")
                .contains("NFC")
                .endsWith(" - 04123");

        assertThat(result.seoDescription())
                .hasSizeLessThanOrEqualTo(160)
                .doesNotContain("<p>")
                .contains("10000mAh USB LED NFC")
                .contains("Disponível em preto, azul marinho e vermelho.")
                .contains("Solicite seu orçamento!");
    }

    @Test
    void avoidsDuplicateWordsAndUnverifiedCommercialClaims() {
        var result = service.generate(new Input(
                "09911",
                "CANECA CANECA TÉRMICA INOX 450ML PERSONALIZADA",
                "Frete grátis para todo o Brasil. Parede dupla a vácuo.",
                "Canecas",
                List.of(),
                null
        ));

        assertThat(result.seoTitle())
                .doesNotContainIgnoringCase("Caneca Caneca")
                .doesNotContainIgnoringCase("Personalizada Personalizada")
                .contains("450ml")
                .endsWith(" - 09911");

        assertThat(result.seoDescription())
                .hasSizeLessThanOrEqualTo(160)
                .doesNotContainIgnoringCase("frete grátis")
                .containsIgnoringCase("Solicite seu orçamento");
    }

    @Test
    void preservesMainReferenceInTitleAndSlugEvenWhenNameIsVeryLong() {
        var result = service.generate(new Input(
                "XBZ-99881",
                "MOCHILA EXECUTIVA IMPERMEÁVEL PARA NOTEBOOK ATÉ 17 POLEGADAS COM ENTRADA USB E COMPARTIMENTO TÉRMICO PREMIUM",
                "Mochila reforçada para eventos corporativos e feiras de negócios.",
                "Mochilas",
                List.of("PRETO", "AZUL MARINHO", "CINZA", "VERDE"),
                null
        ));

        assertThat(result.seoTitle())
                .hasSizeLessThanOrEqualTo(70)
                .endsWith(" - XBZ-99881");

        assertThat(result.seoSlug())
                .matches("^[a-z0-9]+(?:-[a-z0-9]+)*$")
                .endsWith("-xbz-99881");

        assertThat(result.seoDescription())
                .hasSizeLessThanOrEqualTo(160)
                .containsIgnoringCase("Solicite seu orçamento");
    }

    @Test
    void validatesManualTitleDescriptionAndSlugConstraints() {
        assertThatThrownBy(() -> service.validateTitle("A".repeat(71)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("70");

        assertThatThrownBy(() -> service.validateDescription("A".repeat(321)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("320");

        assertThat(service.validateDescription("A".repeat(200))).hasSize(200);

        assertThatThrownBy(() -> service.validateSlug("Caneca Térmica/123"))
                .isInstanceOf(BusinessException.class);

        assertThat(service.validateSlug("caneca-termica-04123")).isEqualTo("caneca-termica-04123");
    }
}
