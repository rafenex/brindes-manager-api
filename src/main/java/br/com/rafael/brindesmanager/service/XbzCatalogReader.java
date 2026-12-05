package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.TreeMap;

@Component
@RequiredArgsConstructor
public class XbzCatalogReader {
    private final ObjectMapper mapper;

    @Value("${app.xbz.catalog.max-bytes:33554432}")
    private long maxBytes;

    @Value("${app.xbz.catalog.max-records:25000}")
    private int maxRecords;

    public record Catalog(List<Variant> variants, boolean completenessConfirmed) {}

    public record Variant(String code, String groupReference, String commercialReference, String name,
                          String description, String primaryColor,
                          String secondaryColor, String category, String imageUrl,
                          BigDecimal height, BigDecimal width, BigDecimal depth, BigDecimal weightGrams, BigDecimal price, Long stock) {}

    static class InvalidCatalog extends IOException {
        InvalidCatalog() { super("Catálogo XBZ inválido"); }
        InvalidCatalog(Throwable cause) { super("Catálogo XBZ inválido", cause); }
    }

    static final class Progress {
        volatile long bytes;
        volatile int records;
    }

    Catalog read(InputStream body, Progress progress) throws IOException {
        var variants = new TreeMap<String, Variant>();
        try (var parser = mapper.getFactory().createParser(new LimitedStream(body, maxBytes, progress))) {
            parser.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            var rowReader = mapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new InvalidCatalog();
            for (var token = parser.nextToken(); token != JsonToken.END_ARRAY; token = parser.nextToken()) {
                if (token != JsonToken.START_OBJECT || ++progress.records > maxRecords) throw new InvalidCatalog();
                Variant variant = parse(rowReader.readTree(parser));
                Variant previous = variants.putIfAbsent(variant.code(), variant);
                if (previous != null && !previous.equals(variant)) throw new InvalidCatalog();
            }
            if (variants.isEmpty() || parser.nextToken() != null) throw new InvalidCatalog();
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new InvalidCatalog(exception);
        }
        // The observed bare array carries no evidence that an omitted code is gone.
        return new Catalog(disambiguateNames(List.copyOf(variants.values())), false);
    }

    static List<Variant> disambiguateNames(List<Variant> items) {
        var byGroup = new java.util.LinkedHashMap<String, List<Variant>>();
        for (var item : items) {
            byGroup.computeIfAbsent(item.groupReference().toLowerCase(java.util.Locale.ROOT), k -> new java.util.ArrayList<>()).add(item);
        }
        var result = new java.util.ArrayList<Variant>(items.size());
        for (var group : byGroup.values()) {
            if (group.size() <= 1) {
                result.addAll(group);
                continue;
            }
            var nameCounts = new java.util.HashMap<String, Integer>();
            for (var v : group) {
                String key = v.name() == null ? "" : v.name().strip().toLowerCase(java.util.Locale.ROOT);
                nameCounts.merge(key, 1, Integer::sum);
            }
            var withColors = new java.util.ArrayList<Variant>(group.size());
            var colorNameCounts = new java.util.HashMap<String, Integer>();
            for (var v : group) {
                String base = v.name() == null ? "" : v.name().strip();
                String candidate = base;
                if (nameCounts.getOrDefault(base.toLowerCase(java.util.Locale.ROOT), 0) > 1) {
                    String color = colorSuffix(v.primaryColor(), v.secondaryColor());
                    if (color != null) {
                        candidate = base.isEmpty() ? color : base + " - " + color;
                    }
                }
                colorNameCounts.merge(candidate.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
                withColors.add(withName(v, candidate.isEmpty() ? null : candidate));
            }
            var seen = new java.util.HashSet<String>();
            for (var v : withColors) {
                String candidate = v.name() == null ? "" : v.name();
                if (colorNameCounts.getOrDefault(candidate.toLowerCase(java.util.Locale.ROOT), 0) > 1
                        || !seen.add(candidate.toLowerCase(java.util.Locale.ROOT))) {
                    String suffix = referenceSuffix(v.commercialReference(), v.code());
                    candidate = candidate.isEmpty() ? suffix : candidate + " (" + suffix + ")";
                    seen.add(candidate.toLowerCase(java.util.Locale.ROOT));
                }
                result.add(withName(v, candidate.isEmpty() ? null : candidate));
            }
        }
        return result;
    }

    private static String colorSuffix(String primary, String secondary) {
        String p = primary == null ? "" : primary.strip();
        String s = secondary == null ? "" : secondary.strip();
        if (!p.isEmpty() && !s.isEmpty() && !p.equalsIgnoreCase(s)) return p + " / " + s;
        if (!p.isEmpty()) return p;
        if (!s.isEmpty()) return s;
        return null;
    }

    private static String referenceSuffix(String commercialReference, String code) {
        String ref = commercialReference != null && !commercialReference.isBlank() ? commercialReference.strip() : code;
        int dash = ref.indexOf('-');
        return dash >= 0 && dash + 1 < ref.length() ? ref.substring(dash + 1) : ref;
    }

    private static Variant withName(Variant v, String name) {
        return new Variant(v.code(), v.groupReference(), v.commercialReference(), name, v.description(),
                v.primaryColor(), v.secondaryColor(), v.category(), v.imageUrl(),
                v.height(), v.width(), v.depth(), v.weightGrams(), v.price(), v.stock());
    }

    private static Variant parse(JsonNode node) throws InvalidCatalog {
        var stock = node.path("QuantidadeDisponivel");
        if (!stock.isMissingNode() && !stock.isNull() && (!stock.isIntegralNumber() || !stock.canConvertToLong())) {
            throw new InvalidCatalog();
        }
        return new Variant(required(node, "CodigoXbz"), required(node, "CodigoAmigavel"),
                text(node, "CodigoComposto"), text(node, "Nome"),
                text(node, "Descricao"), text(node, "CorWebPrincipal"), text(node, "CorWebSecundaria"),
                text(node, "WebTipo"), image(text(node, "ImageLink")),
                decimal(node, "Altura"), decimal(node, "Largura"), decimal(node, "Profundidade"), weight(node.path("Peso")),
                decimal(node, "PrecoVenda"), stock.isIntegralNumber() ? stock.longValue() : null);
    }

    private static String required(JsonNode node, String key) throws InvalidCatalog {
        String value = text(node, key);
        if (value == null) throw new InvalidCatalog();
        return value;
    }

    private static String text(JsonNode node, String key) {
        String value = node.path(key).textValue();
        return value == null || value.isBlank() ? null : value;
    }

    private static BigDecimal weight(JsonNode value) {
        if (value.isNumber()) return value.decimalValue();
        if (!value.isTextual()) return null;
        try {
            return new BigDecimal(value.asText().strip().replace(',', '.'));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode node, String key) throws InvalidCatalog {
        var value = node.path(key);
        if (value.isNull() || value.isMissingNode()) return null;
        if (!value.isNumber()) throw new InvalidCatalog();
        return value.decimalValue();
    }

    private static String image(String value) {
        if (value == null) return null;
        try {
            URI url = URI.create(value);
            return "https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null
                    ? value : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static final class LimitedStream extends FilterInputStream {
        private long remaining;
        private final Progress progress;

        LimitedStream(InputStream stream, long limit, Progress progress) {
            super(stream);
            remaining = limit;
            this.progress = progress;
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value != -1) count(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = in.read(bytes, offset, (int) Math.min(length, remaining + 1));
            if (count > 0) count(count);
            return count;
        }

        private void count(int count) throws IOException {
            progress.bytes += count;
            remaining -= count;
            if (remaining < 0) throw new InvalidCatalog();
        }
    }
}
