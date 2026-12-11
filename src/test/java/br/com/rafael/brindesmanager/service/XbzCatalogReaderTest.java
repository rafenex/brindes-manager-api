package br.com.rafael.brindesmanager.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogReaderTest {

    @Test
    void disambiguatesDuplicateVariantNamesUsingColorsThenReferenceSuffixIdempotently() {
        var v1 = new XbzCatalogReader.Variant("X1", "03011C", "03011C-AMA", "CANETA PLÁSTICA", null, "BRANCO", "AMARELO", null, null, null, null, null, null, null, null);
        var v2 = new XbzCatalogReader.Variant("X2", "03011C", "03011C-AZU", "CANETA PLÁSTICA", null, "BRANCO", "AZUL", null, null, null, null, null, null, null, null);
        var v3 = new XbzCatalogReader.Variant("X3", "03011C", "03011C-AZU2", "CANETA PLÁSTICA", null, "BRANCO", "AZUL", null, null, null, null, null, null, null, null);
        var v4 = new XbzCatalogReader.Variant("X4", "99999", "99999", "PRODUTO SIMPLES", null, "PRETO", null, null, null, null, null, null, null, null, null);

        var input = List.of(v1, v2, v3, v4);
        var first = XbzCatalogReader.disambiguateNames(input);
        var second = XbzCatalogReader.disambiguateNames(input);

        assertThat(first).extracting(XbzCatalogReader.Variant::name).containsExactly(
                "CANETA PLÁSTICA - BRANCO / AMARELO",
                "CANETA PLÁSTICA - BRANCO / AZUL (AZU)",
                "CANETA PLÁSTICA - BRANCO / AZUL (AZU2)",
                "PRODUTO SIMPLES"
        );
        assertThat(second).extracting(XbzCatalogReader.Variant::name)
                .containsExactlyElementsOf(first.stream().map(XbzCatalogReader.Variant::name).toList());
    }
}
