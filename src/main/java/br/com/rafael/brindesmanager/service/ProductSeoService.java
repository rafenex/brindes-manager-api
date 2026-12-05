package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class ProductSeoService {
    public static final int MAX_TITLE_LENGTH = 70;
    public static final int RECOMMENDED_DESCRIPTION_LENGTH = 160;
    public static final int MAX_DESCRIPTION_LENGTH = 320;
    public static final int MAX_SLUG_LENGTH = 200;
    private static final int GENERATED_SLUG_MAX = 160;

    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern HTML_TAGS = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");

    private static final Set<String> FEMININE_NOUNS = Set.of(
            "caneca", "garrafa", "mochila", "bolsa", "sacola", "pasta", "agenda",
            "caneta", "necessaire", "lancheira", "garrafinha", "camiseta", "jaqueta",
            "blusa", "toalha", "manta", "almofada", "luminaria", "caixa", "maleta",
            "carteira", "etiqueta", "capa", "faca", "tabua", "taca", "xicara", "bandeja",
            "cesta", "ecobag", "pochete", "viseira", "meia", "sombrinha", "balanca", "regua",
            "calculadora", "bateria", "lanterna", "squeeze-termica"
    );

    public record Input(
            String reference,
            String name,
            String description,
            String categoryName,
            List<String> colors,
            String characteristics
    ) {
    }

    public record Generated(
            String seoTitle,
            String seoDescription,
            String seoSlug
    ) {
    }

    public Generated generate(Input input) {
        String name = cleanText(input.name());
        String reference = cleanText(input.reference());
        String category = cleanText(input.categoryName());
        String description = stripHtml(input.description());
        String characteristics = cleanText(input.characteristics());
        List<String> colors = cleanColors(input.colors());

        String title = generateTitle(name, reference);
        String slug = generateSlug(name, reference);
        String metaDescription = generateDescription(name, category, description, colors, characteristics);
        return new Generated(title, metaDescription, slug);
    }

    public String generateTitle(String rawName, String rawReference) {
        String name = cleanText(rawName);
        String reference = cleanText(rawReference);
        if (name.isEmpty() && reference.isEmpty()) {
            return "Brinde Corporativo Personalizado";
        }
        if (name.isEmpty()) {
            return truncateWordBoundary(reference, MAX_TITLE_LENGTH);
        }

        String commercialWord = alreadyMentionsPersonalized(name) ? "" : " " + personalizedAdjective(name);
        String suffix = reference.isEmpty() ? "" : " - " + reference;

        // If reference alone + separator exceeds max length, keep reference trimmed safely
        if (suffix.length() >= MAX_TITLE_LENGTH) {
            return truncateHard(reference, MAX_TITLE_LENGTH);
        }

        String fullWithCommercial = name + commercialWord + suffix;
        if (fullWithCommercial.length() <= MAX_TITLE_LENGTH) {
            return fullWithCommercial;
        }

        // Try without adding commercial adjective if fullWithCommercial overflows
        String withoutCommercial = name + suffix;
        if (withoutCommercial.length() <= MAX_TITLE_LENGTH) {
            return withoutCommercial;
        }

        int availableForName = MAX_TITLE_LENGTH - suffix.length();
        String trimmedName = truncateWordBoundary(name, availableForName);
        if (trimmedName.isEmpty()) {
            return truncateHard(reference, MAX_TITLE_LENGTH);
        }
        return trimmedName + suffix;
    }

    public String generateSlug(String rawName, String rawReference) {
        String nameSlug = toSlugPart(rawName);
        String refSlug = toSlugPart(rawReference);

        if (nameSlug.isEmpty() && refSlug.isEmpty()) {
            return "produto";
        }
        if (refSlug.isEmpty()) {
            return trimSlug(nameSlug, GENERATED_SLUG_MAX);
        }
        if (nameSlug.isEmpty()) {
            return trimSlug(refSlug, GENERATED_SLUG_MAX);
        }
        if (nameSlug.endsWith("-" + refSlug) || nameSlug.equals(refSlug)) {
            return trimSlug(nameSlug, GENERATED_SLUG_MAX);
        }

        String combined = nameSlug + "-" + refSlug;
        if (combined.length() <= GENERATED_SLUG_MAX) {
            return combined;
        }

        int availableForName = GENERATED_SLUG_MAX - refSlug.length() - 1;
        if (availableForName <= 0) {
            return trimSlug(refSlug, GENERATED_SLUG_MAX);
        }
        String trimmedName = trimSlug(nameSlug, availableForName);
        return trimmedName.isEmpty() ? trimSlug(refSlug, GENERATED_SLUG_MAX) : trimmedName + "-" + refSlug;
    }

    public String generateDescription(
            String rawName,
            String rawCategory,
            String rawDescription,
            List<String> colors,
            String rawCharacteristics
    ) {
        String name = cleanText(rawName);
        String category = cleanText(rawCategory);
        String description = stripHtml(rawDescription);
        String characteristics = cleanText(rawCharacteristics);
        String adj = personalizedAdjective(name);

        String lead = name.isEmpty()
                ? "Brinde corporativo personalizado"
                : (alreadyMentionsPersonalized(name) ? name : name + " " + adj);

        String categoryPhrase = "";
        if (!category.isEmpty() && !containsIgnoreCaseNormalized(lead, category)) {
            categoryPhrase = " na categoria " + category;
        }

        String corporatePhrase = containsIgnoreCaseNormalized(lead, "brinde")
                ? " para empresas e eventos"
                : ", ideal para brindes corporativos";

        String cta = "Solicite seu orçamento!";

        String extra = buildCommercialHighlight(colors, characteristics, description, name);

        // Assemble candidates from richest to most compact, prioritizing <= 160 chars
        List<String> candidates = List.of(
                joinSentences(lead + corporatePhrase + ".", extra, cta),
                joinSentences(lead + categoryPhrase + corporatePhrase + ".", cta),
                joinSentences(lead + corporatePhrase + ".", cta),
                joinSentences(lead + ".", cta)
        );

        for (String candidate : candidates) {
            if (candidate.length() <= RECOMMENDED_DESCRIPTION_LENGTH) {
                return candidate;
            }
        }

        // Fit lead + CTA within 160 chars preserving CTA
        int maxLead = RECOMMENDED_DESCRIPTION_LENGTH - cta.length() - 2;
        if (maxLead > 20) {
            String trimmedLead = truncateWordBoundary(lead + corporatePhrase, maxLead);
            String combined = ensureEndsWithPunctuation(trimmedLead) + " " + cta;
            if (combined.length() <= RECOMMENDED_DESCRIPTION_LENGTH) {
                return combined;
            }
        }
        return truncateWordBoundary(lead + ". " + cta, RECOMMENDED_DESCRIPTION_LENGTH);
    }

    public String validateTitle(String title) {
        String clean = cleanNullable(title);
        if (clean != null && clean.length() > MAX_TITLE_LENGTH) {
            throw new BusinessException("O título SEO deve ter no máximo " + MAX_TITLE_LENGTH + " caracteres");
        }
        return clean;
    }

    public String validateDescription(String description) {
        String clean = cleanNullable(description);
        if (clean != null && clean.length() > MAX_DESCRIPTION_LENGTH) {
            throw new BusinessException("A meta description deve ter no máximo " + MAX_DESCRIPTION_LENGTH + " caracteres");
        }
        return clean;
    }

    public String validateSlug(String slug) {
        String clean = cleanNullable(slug);
        if (clean == null) {
            return null;
        }
        if (clean.length() > MAX_SLUG_LENGTH || !SLUG_PATTERN.matcher(clean).matches()) {
            throw new BusinessException("A URL amigável deve conter apenas letras minúsculas sem acento, números e hífens");
        }
        return clean;
    }

    public static String normalizeExistingSlug(String value) {
        String slug = toSlugPart(value);
        if (slug.isEmpty()) {
            return null;
        }
        return trimSlug(slug, MAX_SLUG_LENGTH);
    }

    private String buildCommercialHighlight(List<String> colors, String characteristics, String description, String name) {
        if (!colors.isEmpty()) {
            List<String> sample = colors.stream().limit(3).toList();
            String colorList = String.join(", ", sample);
            if (colors.size() > 3) {
                return "Disponível em " + colorList + " e mais cores.";
            }
            return "Disponível em " + colorList + ".";
        }
        if (!characteristics.isEmpty()) {
            String snippet = truncateWordBoundary(characteristics, 55);
            if (!snippet.isEmpty()) {
                return ensureEndsWithPunctuation(snippet);
            }
        }
        if (!description.isEmpty() && !containsIgnoreCaseNormalized(name, description)) {
            String firstSentence = firstMeaningfulClause(description, name);
            if (!firstSentence.isEmpty()) {
                return ensureEndsWithPunctuation(truncateWordBoundary(firstSentence, 58));
            }
        }
        return "";
    }

    private static String firstMeaningfulClause(String description, String name) {
        String[] parts = description.split("[.!?;\\n]+");
        for (String part : parts) {
            String clean = cleanText(part);
            if (clean.length() >= 12 && !containsIgnoreCaseNormalized(clean, "preço unitário estimado")
                    && !containsIgnoreCaseNormalized(clean, "disponibilidade está sujeita")
                    && !clean.equalsIgnoreCase(name)) {
                return clean;
            }
        }
        return "";
    }

    private static String joinSentences(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            String clean = cleanText(part);
            if (clean.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(clean);
        }
        return sb.toString();
    }

    private static String ensureEndsWithPunctuation(String text) {
        String clean = cleanText(text);
        if (clean.isEmpty()) {
            return "";
        }
        char last = clean.charAt(clean.length() - 1);
        if (last == '.' || last == '!' || last == '?') {
            return clean;
        }
        return clean + ".";
    }

    private static String personalizedAdjective(String name) {
        String normalized = normalizeAsciiLower(name);
        if (normalized.isEmpty()) {
            return "Personalizado";
        }
        String firstWord = normalized.split("\\s+")[0];
        if (FEMININE_NOUNS.contains(firstWord)) {
            return "Personalizada";
        }
        if (firstWord.endsWith("a") && !firstWord.endsWith("ma") && !firstWord.equals("porta") && !firstWord.equals("guarda")) {
            return "Personalizada";
        }
        return "Personalizado";
    }

    private static boolean alreadyMentionsPersonalized(String text) {
        String normalized = normalizeAsciiLower(text);
        return normalized.contains("personalizad") || normalized.contains("gravacao");
    }

    private static boolean containsIgnoreCaseNormalized(String haystack, String needle) {
        String h = normalizeAsciiLower(haystack);
        String n = normalizeAsciiLower(needle);
        return !n.isEmpty() && h.contains(n);
    }

    private static String normalizeAsciiLower(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD);
        return WHITESPACE.matcher(ACCENTS.matcher(decomposed).replaceAll("").toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    private static String toSlugPart(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String ascii = ACCENTS.matcher(Normalizer.normalize(value, Normalizer.Form.NFD))
                .replaceAll("")
                .toLowerCase(Locale.ROOT);
        String slug = NON_ALNUM.matcher(ascii).replaceAll("-");
        return stripEdgeHyphens(slug);
    }

    private static String trimSlug(String slug, int maxLength) {
        if (slug.length() <= maxLength) {
            return stripEdgeHyphens(slug);
        }
        String cut = slug.substring(0, maxLength);
        int lastHyphen = cut.lastIndexOf('-');
        if (lastHyphen > maxLength / 2) {
            cut = cut.substring(0, lastHyphen);
        }
        return stripEdgeHyphens(cut);
    }

    private static String stripEdgeHyphens(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == '-') start++;
        while (end > start && s.charAt(end - 1) == '-') end--;
        return s.substring(start, end);
    }

    private static String truncateWordBoundary(String text, int maxLength) {
        String clean = cleanText(text);
        if (clean.length() <= maxLength) {
            return clean;
        }
        if (maxLength <= 0) {
            return "";
        }
        String cut = clean.substring(0, maxLength).stripTrailing();
        if (maxLength < clean.length() && !Character.isWhitespace(clean.charAt(maxLength))) {
            int lastSpace = cut.lastIndexOf(' ');
            if (lastSpace > 0) {
                cut = cut.substring(0, lastSpace).stripTrailing();
            }
        }
        return cut.replaceAll("[,;:\\-–]+$", "").strip();
    }

    private static String truncateHard(String text, int maxLength) {
        String clean = cleanText(text);
        return clean.length() <= maxLength ? clean : clean.substring(0, maxLength).strip();
    }

    private static List<String> cleanColors(List<String> colors) {
        if (colors == null || colors.isEmpty()) {
            return List.of();
        }
        var unique = new LinkedHashSet<String>();
        for (String c : colors) {
            String clean = cleanText(c);
            if (!clean.isEmpty()) {
                unique.add(clean);
            }
        }
        return List.copyOf(unique);
    }

    private static String stripHtml(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String withoutTags = HTML_TAGS.matcher(html).replaceAll(" ");
        return cleanText(withoutTags.replace("&nbsp;", " "));
    }

    private static String cleanText(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return WHITESPACE.matcher(value).replaceAll(" ").strip();
    }

    private static String cleanNullable(String value) {
        String clean = cleanText(value);
        return clean.isEmpty() ? null : clean;
    }
}
