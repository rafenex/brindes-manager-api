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
    void generatesCommercialSeoWithMainReferenceAtEndOfTitleAndSlug() {
        var result = service.generate(new Input(
                "04123",
                "Caneca Térmica Inox 450ml",
                "<p>Caneca com parede dupla a vácuo e tampa vedante.</p>",
                "Canecas e Copos",
                List.of("Preto", "Prata"),
                null
        ));

        assertThat(result.seoTitle())
                .hasSizeLessThanOrEqualTo(70)
                .contains("Personalizada")
                .endsWith(" - 04123");

        assertThat(result.seoSlug())
                .matches("^[a-z0-9]+(?:-[a-z0-9]+)*$")
                .endsWith("-04123");

        assertThat(result.seoDescription())
                .hasSizeLessThanOrEqualTo(160)
                .doesNotContain("<p>")
                .containsIgnoringCase("personalizada")
                .containsIgnoringCase("brindes corporativos")
                .containsIgnoringCase("Solicite seu orçamento");
    }

    @Test
    void preservesMainReferenceInTitleAndSlugEvenWhenNameIsVeryLong() {
        var result = service.generate(new Input(
                "XBZ-99881",
                "Mochila Executiva Impermeável para Notebook até 17 Polegadas com Entrada USB e Compartimento Térmico Premium",
                "Mochila reforçada para eventos corporativos e feiras de negócios.",
                "Mochilas",
                List.of("Preto", "Azul Marinho", "Cinza", "Verde"),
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
