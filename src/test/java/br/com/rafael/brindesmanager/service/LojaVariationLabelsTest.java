package br.com.rafael.brindesmanager.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LojaVariationLabelsTest {
    @Test
    void collapsesEqualColorsAndUsesConfirmedTones() {
        var labels = LojaVariationLabels.names(List.of(
                entry(1, "AZUL", "Azul", "AZC", null, null, null),
                entry(2, "AZUL", "AZUL", "AZE", null, null, null),
                entry(3, "BRANCO", "AMARELO", "BCO/AMA", null, null, null),
                entry(4, "BRANCO", "AZUL", "BCO/AZE", null, null, null)));
        assertThat(labels).containsEntry(1L, "Azul claro").containsEntry(2L, "Azul escuro")
                .containsEntry(3L, "Branco/Amarelo").containsEntry(4L, "Branco/Azul escuro");
    }

    @Test
    void usesCapacityAndSizeAndLeavesUnverifiedTonesForManualReview() {
        var entries = List.of(
                entry(1, "CINZA", "CINZA", "CZ1", null, "Bolsa 26 L", null),
                entry(2, "CINZA", "CINZA", "CZ2", null, "Bolsa 36 litros", null),
                entry(3, "VERDE", null, null, "M", null, null),
                entry(4, "VERDE", null, null, "P", null, null),
                entry(5, "AZUL", "AZUL", "AZ1", null, null, null),
                entry(6, "AZUL", "AZUL", "AZ2", null, null, null),
                entry(7, "AZUL", "AZUL", "AZ3", null, null, "Azul petróleo"));
        var names = LojaVariationLabels.names(entries);
        assertThat(names).containsEntry(1L, "Cinza · 26 L").containsEntry(2L, "Cinza · 36 L")
                .containsEntry(3L, "Verde - M").containsEntry(4L, "Verde - P")
                .containsEntry(7L, "Azul petróleo");
        assertThat(LojaVariationLabels.duplicates(entries, names)).containsExactly(List.of(entries.get(4), entries.get(5)));
    }

    private LojaVariationLabels.Entry entry(long id, String primary, String secondary, String suffix,
                                             String size, String title, String commercialName) {
        return new LojaVariationLabels.Entry(id, primary, secondary, size, suffix, commercialName, title,
                null, null, null, null, null);
    }
}
