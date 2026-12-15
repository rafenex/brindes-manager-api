package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.OrderItemCustomText;
import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class GmailQuoteParser {
    public record Line(
            String name,
            String sku,
            String variation,
            Integer quantity,
            BigDecimal unitPrice,
            BigDecimal total,
            Long variantId,
            String composedImageUrl,
            String logoImageUrl,
            Double logoPosX,
            Double logoPosY,
            Double logoScale,
            Double logoRotation,
            Boolean logoRemoveWhiteBg,
            String logoWhiteBgMode,
            List<OrderItemCustomText> customTexts,
            Integer productRotation,
            List<OrderItemCustomizationElement> customizationElements
    ) {
        public Line(String name, String sku, String variation, Integer quantity, BigDecimal unitPrice, BigDecimal total,
                    Long variantId) {
            this(name, sku, variation, quantity, unitPrice, total, variantId,
                    null, null, null, null, null, null, null, null, null, null, null);
        }

        public Line(String name, String sku, String variation, Integer quantity, BigDecimal unitPrice, BigDecimal total,
                    Long variantId, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg) {
            this(name, sku, variation, quantity, unitPrice, total, variantId,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, null, null, null, null);
        }

        public Line(String name, String sku, String variation, Integer quantity, BigDecimal unitPrice, BigDecimal total,
                    Long variantId, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode) {
            this(name, sku, variation, quantity, unitPrice, total, variantId,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, null, null, null);
        }

        public Line(String name, String sku, String variation, Integer quantity, BigDecimal unitPrice, BigDecimal total,
                    Long variantId, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode,
                    List<OrderItemCustomText> customTexts) {
            this(name, sku, variation, quantity, unitPrice, total, variantId,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, customTexts, null, null);
        }

        public Line(String name, String sku, String variation, Integer quantity, BigDecimal unitPrice, BigDecimal total,
                    Long variantId, String composedImageUrl, String logoImageUrl,
                    Double logoPosX, Double logoPosY, Double logoScale, Double logoRotation,
                    Boolean logoRemoveWhiteBg, String logoWhiteBgMode,
                    List<OrderItemCustomText> customTexts, Integer productRotation) {
            this(name, sku, variation, quantity, unitPrice, total, variantId,
                    composedImageUrl, logoImageUrl, logoPosX, logoPosY, logoScale, logoRotation,
                    logoRemoveWhiteBg, logoWhiteBgMode, customTexts, productRotation, null);
        }
    }
    public record Draft(String name, String document, String email, String phone, String postalCode, String message,
                 BigDecimal total, List<Line> items) {
        @Override public String toString() { return "Store quote draft"; }
    }
    record Content(String original, String text, String html) {}

    private GmailQuoteParser() {}

    static String header(JsonNode message, String name) {
        for (var header : message.path("payload").path("headers")) {
            if (name.equalsIgnoreCase(header.path("name").asText())) return header.path("value").asText();
        }
        return "";
    }

    static Content content(JsonNode message) {
        var payload = message.path("payload");
        String plain = part(payload, "text/plain");
        String html = part(payload, "text/html");
        String text = HtmlUtils.htmlUnescape(html.replaceAll("(?is)<(?:script|style)\\b[^>]*>.*?</(?:script|style)>", "")
                .replaceAll("(?i)</t[dh]\\s*>", " | ")
                .replaceAll("(?i)<br\\b[^>]*>|</(?:p|div|tr|li|h[1-6])\\s*>", "\n")
                .replaceAll("(?s)<[^>]*>", ""));
        return new Content(plain.isBlank() ? html : plain, plain.isBlank() ? text : plain, html);
    }

    private static String part(JsonNode node, String type) {
        if (type.equalsIgnoreCase(node.path("mimeType").asText()) && node.path("filename").asText().isEmpty()) {
            String data = node.path("body").path("data").asText();
            if (!data.isEmpty()) return new String(Base64.getUrlDecoder().decode(data), StandardCharsets.UTF_8);
        }
        for (var child : node.path("parts")) {
            String content = part(child, type);
            if (!content.isBlank()) return content;
        }
        return "";
    }

    private static final Pattern ROW = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>");
    private static final Pattern CELL = Pattern.compile("(?is)<(th|td)\\b[^>]*>(.*?)</\\1\\s*>");
    private static final Pattern VARIATION = Pattern.compile(
            "(?is)\\s+-\\s+((?:cor|tamanho|varia[cç][aã]o|op[cç][aã]o)\\s*:.+)$");

    private static final Pattern INLINE_EMAIL = Pattern.compile(
            "(?i)\\s*[-–|]\\s*e-?mail\\s*:\\s*([A-Z0-9._%+\\-]+@[A-Z0-9.\\-]+\\.[A-Z]{2,})");

    static Draft parseStored(String original) {
        if (original.indexOf('<') < 0 || !original.toLowerCase(Locale.ROOT).contains("<tr")) return parse(original);
        return parse(new Content(original, displayOriginal(original), original));
    }

    static String displayOriginal(String original) {
        String text = original.toLowerCase(Locale.ROOT).contains("<tr")
                ? htmlText(original.replaceAll("(?i)</t[dh]\\s*>", " "))
                : original;
        return text.lines().map(String::strip).filter(line -> !line.isBlank())
                .map(line -> line.replaceAll("[\\p{Zs}\\t]+", " "))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    static Draft parse(Content content) {
        Draft plain = parse(content.text());
        if (content.html().isBlank()) return plain;

        var lines = new ArrayList<Line>();
        var fields = new StringBuilder();
        List<String> columns = List.of();
        var rows = ROW.matcher(content.html());
        while (rows.find()) {
            var cells = new ArrayList<String>();
            var cell = CELL.matcher(rows.group(1));
            boolean header = false;
            while (cell.find()) {
                header |= cell.group(1).equalsIgnoreCase("th");
                cells.add(htmlText(cell.group(2)));
            }
            if (cells.isEmpty()) continue;
            if (header) {
                var keys = cells.stream().map(GmailQuoteParser::key).toList();
                if (keys.contains("product") && keys.contains("quantity") && keys.contains("sku")) columns = keys;
                continue;
            }
            // The notification can put an unlabeled thumbnail before the five product columns.
            if (!columns.isEmpty() && cells.size() == columns.size() + 1 && cells.getFirst().isBlank()) {
                cells.removeFirst();
            }
            if (!columns.isEmpty() && cells.size() == columns.size()) {
                var values = new LinkedHashMap<String, String>();
                for (int i = 0; i < columns.size(); i++) values.put(columns.get(i), cells.get(i));
                if (quantity(values.get("quantity")) != null && !values.getOrDefault("product", "").isBlank()) {
                    lines.add(line(values));
                    continue;
                }
            }
            for (int i = 0; i < cells.size(); i++) {
                String value = cells.get(i);
                if (value.isBlank()) continue;
                fields.append(value);
                if (value.endsWith(":") && i + 1 < cells.size()) fields.append(' ').append(cells.get(++i));
                fields.append('\n');
            }
        }
        Draft html = parse(fields.toString());
        return new Draft(prefer(html.name(), plain.name()), prefer(html.document(), plain.document()),
                prefer(html.email(), plain.email()), prefer(html.phone(), plain.phone()),
                prefer(html.postalCode(), plain.postalCode()), prefer(html.message(), prefer(plain.message(), unlabeledMessage(displayOriginal(content.html())))),
                html.total() == null ? plain.total() : html.total(),
                lines.isEmpty() ? plain.items() : List.copyOf(lines));
    }

    private static String htmlText(String value) {
        return HtmlUtils.htmlUnescape(value.replaceAll("(?is)<(?:script|style)\\b[^>]*>.*?</(?:script|style)>", "")
                .replaceAll("(?i)<br\\b[^>]*>|</(?:p|div|li)\\s*>", "\n")
                .replaceAll("(?s)<[^>]*>", "")).replace('\u00a0', ' ').strip();
    }

    private static String prefer(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    static Draft parse(String text) {
        var contact = new LinkedHashMap<String, String>();
        var items = new ArrayList<Line>();
        var item = new LinkedHashMap<String, String>();
        List<String> columns = List.of();
        boolean readingMessage = false;
        for (String value : text.split("\\R")) {
            String row = value.strip();
            if (row.isEmpty()) continue;
            if (row.contains("|")) {
                List<String> cells = new ArrayList<>(List.of(row.split("\\|", -1)));
                if (cells.getFirst().isBlank()) cells.removeFirst();
                if (!cells.isEmpty() && cells.getLast().isBlank()) cells.removeLast();
                var keys = cells.stream().map(GmailQuoteParser::key).toList();
                if (keys.contains("quantity") && (keys.contains("sku") || keys.contains("product"))) {
                    columns = keys;
                    readingMessage = false;
                    continue;
                }
                if (!columns.isEmpty() && columns.size() == cells.size()) {
                    var values = new LinkedHashMap<String, String>();
                    for (int i = 0; i < columns.size(); i++) values.put(columns.get(i), cells.get(i).strip());
                    if (quantity(values.get("quantity")) != null) {
                        items.add(line(values));
                        continue;
                    }
                }
                if (cells.size() == 2) row = cells.getFirst() + ": " + cells.getLast();
            }
            int separator = row.indexOf(':');
            String field = separator < 0 ? "" : key(row.substring(0, separator));
            String content = separator < 0 ? "" : row.substring(separator + 1).strip();
            switch (field) {
                case "product", "sku", "variation", "quantity", "unit", "itemTotal" -> {
                    if ((field.equals("product") || field.equals("sku")) && item.containsKey(field)) {
                        items.add(line(item));
                        item.clear();
                    }
                    item.put(field, content);
                }
                case "name" -> {
                    var email = INLINE_EMAIL.matcher(content);
                    if (email.find()) {
                        contact.putIfAbsent("email", email.group(1));
                        content = content.substring(0, email.start()).strip();
                    }
                    contact.putIfAbsent("name", content);
                }
                case "document", "email", "phone", "postal", "message", "total" -> contact.putIfAbsent(field, content);
                default -> {
                    if (readingMessage) contact.merge("message", row, (a, b) -> a.isBlank() ? b : a + "\n" + b);
                }
            }
            if (!field.isEmpty()) readingMessage = field.equals("message");
        }
        if (item.containsKey("product") || item.containsKey("sku")) items.add(line(item));
        return new Draft(contact.get("name"), contact.get("document"), contact.get("email"), contact.get("phone"),
                contact.get("postal"), prefer(contact.get("message"), unlabeledMessage(text)), money(contact.get("total")), List.copyOf(items));
    }

    private static String unlabeledMessage(String text) {
        var message = new ArrayList<String>();
        boolean afterPostalCode = false;
        for (String line : text.lines().map(String::strip).filter(value -> !value.isEmpty()).toList()) {
            String heading = normalize(line);
            if (heading.matches("cep\\s*:\\s*\\d{5}-?\\d{3}")) {
                afterPostalCode = true;
                continue;
            }
            if (!afterPostalCode) continue;
            if (heading.matches("pedido\\s*:?")) {
                return message.isEmpty() ? null : String.join("\n", message);
            }
            message.add(line);
        }
        return null;
    }

    private static Line line(Map<String, String> item) {
        return recoverVariation(new Line(item.get("product"), item.get("sku"), item.get("variation"),
                quantity(item.get("quantity")), money(item.get("unit")),
                money(item.getOrDefault("itemTotal", item.get("total"))), null));
    }

    static Line recoverVariation(Line item) {
        if (item.name() == null || item.variation() != null && !item.variation().isBlank()) return item;
        var suffix = VARIATION.matcher(item.name());
        if (!suffix.find()) return item;
        String name = item.name().substring(0, suffix.start()).strip();
        if (name.contains("\n")) name = name.lines().filter(line -> !line.isBlank()).findFirst().orElse(name).strip();
        return new Line(name, item.sku(), suffix.group(1).replaceAll("\\s+", " ").strip(),
                item.quantity(), item.unitPrice(), item.total(), item.variantId(),
                item.composedImageUrl(), item.logoImageUrl(), item.logoPosX(), item.logoPosY(),
                item.logoScale(), item.logoRotation(), item.logoRemoveWhiteBg(), item.logoWhiteBgMode(),
                item.customTexts(), item.productRotation(), item.customizationElements());
    }

    private static String key(String value) {
        return switch (normalize(value).strip()) {
            case "nome", "cliente", "nome do cliente", "nome completo" -> "name";
            case "cpf", "cnpj", "cpf/cnpj", "documento" -> "document";
            case "e-mail", "email" -> "email";
            case "telefone", "celular", "whatsapp" -> "phone";
            case "cep" -> "postal";
            case "mensagem", "mensagem do cliente", "observacao", "observacoes", "observacoes do cliente", "comentario", "comentarios" -> "message";
            case "produto", "produtos", "item", "nome do produto" -> "product";
            case "sku", "referencia", "codigo" -> "sku";
            case "variacao", "variante", "opcao" -> "variation";
            case "quantidade", "qtd", "qtde" -> "quantity";
            case "preco", "preco unitario", "valor unitario", "unitario" -> "unit";
            case "subtotal", "total do item" -> "itemTotal";
            case "total", "total estimado", "valor total" -> "total";
            default -> "";
        };
    }

    static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static Integer quantity(String value) {
        if (value == null) return null;
        var match = Pattern.compile("^(\\d+)(?:\\s*(?:un\\.?|unidades?))?$", Pattern.CASE_INSENSITIVE).matcher(value);
        if (!match.matches()) return null;
        try {
            int result = Integer.parseInt(match.group(1));
            return result > 0 ? result : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static BigDecimal money(String value) {
        if (value == null) return null;
        String clean = value.replace("R$", "").strip();
        if (clean.contains(",")) clean = clean.replace(".", "").replace(',', '.');
        if (!clean.matches("\\d{1,12}(?:\\.\\d{1,2})?")) return null;
        return new BigDecimal(clean);
    }
}
