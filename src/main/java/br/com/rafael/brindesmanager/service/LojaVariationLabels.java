package br.com.rafael.brindesmanager.service;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

final class LojaVariationLabels {
    private record Tone(String family, String label) {}
    private static final Map<String, Tone> XBZ_TONES = Map.ofEntries(
            Map.entry("AZC", new Tone("azul", "Azul claro")),
            Map.entry("AZE", new Tone("azul", "Azul escuro")),
            Map.entry("AZM", new Tone("azul", "Azul marinho")),
            Map.entry("AZR", new Tone("azul", "Azul royal")),
            Map.entry("TUR", new Tone("azul", "Turquesa")),
            Map.entry("VDC", new Tone("verde", "Verde claro")),
            Map.entry("VDE", new Tone("verde", "Verde escuro")),
            Map.entry("VLM", new Tone("verde", "Verde-limão")),
            Map.entry("CZC", new Tone("cinza", "Cinza claro")),
            Map.entry("CZE", new Tone("cinza", "Cinza escuro")),
            Map.entry("GRA", new Tone("cinza", "Grafite")),
            Map.entry("RSC", new Tone("rosa", "Rosa claro")),
            Map.entry("RSE", new Tone("rosa", "Rosa escuro")),
            Map.entry("MAC", new Tone("marrom", "Marrom claro")),
            Map.entry("MAE", new Tone("marrom", "Marrom escuro")),
            Map.entry("VME", new Tone("vermelho", "Vermelho escuro")));
    private static final Pattern CAPACITY = Pattern.compile(
            "(?i)(?<![\\d,.])(\\d+(?:[,.]\\d+)?)[\\s-]*(ml|litros?|l)\\b");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    record Entry(long id, String primary, String secondary, String size, String xbzSuffix, String commercialName,
                 String name, String description, String supplierImage, BigDecimal height, BigDecimal width,
                 BigDecimal depth) {}
    private LojaVariationLabels() {}

    static Map<Long, String> names(List<Entry> entries) {
        var labels = new LinkedHashMap<Long, String>();
        entries.forEach(entry -> labels.put(entry.id(), base(entry)));
        for (var same : duplicates(entries, labels)) {
            for (var entry : same) {
                if (present(entry.commercialName())) continue;
                String capacity = capacity(entry);
                if (capacity != null) labels.computeIfPresent(entry.id(), (id, label) -> label + " · " + capacity);
            }
        }
        for (var same : duplicates(entries, labels)) {
            for (var entry : same) {
                if (present(entry.commercialName()) || !positive(entry.height())
                        || !positive(entry.width()) || !positive(entry.depth())) continue;
                String dimensions = decimal(entry.height()) + " × " + decimal(entry.width()) + " × " + decimal(entry.depth()) + " cm";
                labels.computeIfPresent(entry.id(), (id, label) -> label + " · " + dimensions);
            }
        }
        return labels;
    }

    static List<List<Entry>> duplicates(List<Entry> entries, Map<Long, String> labels) {
        var groups = new LinkedHashMap<String, List<Entry>>();
        entries.forEach(entry -> groups.computeIfAbsent(key(labels.get(entry.id())), ignored -> new ArrayList<>()).add(entry));
        return groups.values().stream().filter(group -> group.size() > 1).toList();
    }

    private static String base(Entry entry) {
        if (present(entry.commercialName())) return entry.commercialName().strip();
        String left = clean(entry.primary());
        String right = clean(entry.secondary());
        if (entry.xbzSuffix() != null) {
            String[] tokens = entry.xbzSuffix().toUpperCase(Locale.ROOT).split("/", -1);
            if (tokens.length == 2) {
                left = tone(left, tokens[0]);
                right = tone(right, tokens[1]);
            } else if (tokens.length == 1) {
                if (Objects.equals(key(left), key(right))) right = null;
                if (right == null) left = tone(left, tokens[0]);
                else if (left == null) right = tone(right, tokens[0]);
            }
        }
        if (Objects.equals(key(left), key(right))) right = null;
        String color = left == null ? right : right == null ? left : left + "/" + right;
        String size = present(entry.size()) ? entry.size().strip() : null;
        if (size != null) return color == null ? size : color + " - " + size;
        return color == null ? "Sem cor" : color;
    }

    private static String tone(String color, String suffix) {
        var tone = XBZ_TONES.get(suffix);
        return tone != null && tone.family().equals(key(color)) ? tone.label() : color;
    }

    private static String capacity(Entry entry) {
        var values = new java.util.HashSet<String>();
        String image = entry.supplierImage();
        if (image != null) image = image.substring(image.lastIndexOf('/') + 1);
        for (String source : new String[]{entry.name(), entry.description(), image}) {
            if (source == null) continue;
            var matcher = CAPACITY.matcher(source);
            while (matcher.find()) {
                var volume = new BigDecimal(matcher.group(1).replace(',', '.'));
                if (matcher.group(2).equalsIgnoreCase("ml")) volume = volume.movePointLeft(3);
                if (positive(volume)) values.add(volume.compareTo(BigDecimal.ONE) < 0
                        ? decimal(volume.movePointRight(3)) + " mL" : decimal(volume) + " L");
            }
        }
        return values.size() == 1 ? values.iterator().next() : null;
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString().replace('.', ',');
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static String clean(String value) {
        if (!present(value)) return null;
        String text = SPACES.matcher(value.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
        return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    private static String key(String value) {
        return value == null ? null : SPACES.matcher(ACCENTS.matcher(Normalizer.normalize(
                value.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)).replaceAll("")).replaceAll(" ");
    }
}
