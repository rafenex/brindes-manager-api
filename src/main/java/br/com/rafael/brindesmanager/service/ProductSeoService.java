package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ProductSeoService {
    public static final int MAX_TITLE_LENGTH = 70;
    public static final int RECOMMENDED_DESCRIPTION_LENGTH = 160;
    public static final int MAX_DESCRIPTION_LENGTH = 320;
    public static final int MAX_SLUG_LENGTH = 200;
    private static final int GENERATED_SLUG_MAX = 160;
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");

    private static final Pattern SLUG_PATTERN = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");
    private static final Pattern HTML_TAGS = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern MEASUREMENT_TOKEN = Pattern.compile(
            "^(\\d+(?:[.,]\\d+)?)(mah|ml|cm|mm|kg|mg|gb|tb|mb|kb|hz|khz|mhz|w|v|a|l|g|m|pol|\"|')$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<String> LOWERCASE_CONNECTORS = Set.of(
            "a", "o", "as", "os", "e", "ou", "de", "da", "do", "das", "dos",
            "em", "na", "no", "nas", "nos", "com", "sem", "para", "por", "pelo", "pela",
            "ao", "aos", "à", "às", "até", "sobre", "entre"
    );

    private static final Set<String> TECHNICAL_ACRONYMS = Set.of(
            "USB", "LED", "NFC", "RFID", "RGB", "UV", "HD", "FHD", "UHD", "HDMI",
            "PVC", "ABS", "EVA", "PET", "TNT", "PP", "PS", "TPU", "PU", "PE", "PC",
            "LCD", "OLED", "GPS", "FM", "AM", "BT", "MP3", "MP4", "AUX", "AC", "DC",
            "A3", "A4", "A5", "A6", "B5", "2D", "3D", "4K", "5G", "QI", "PD", "QC",
            "IPX4", "IPX5", "IPX6", "IPX7", "IP54", "IP65", "IP67", "IP68", "BPA", "UVC"
    );

    private static final Set<String> FEMININE_NOUNS = Set.of(
            "caneca", "garrafa", "mochila", "bolsa", "sacola", "pasta", "agenda",
            "caneta", "necessaire", "lancheira", "garrafinha", "camiseta", "jaqueta",
            "blusa", "toalha", "manta", "almofada", "luminaria", "caixa", "maleta",
            "carteira", "etiqueta", "capa", "faca", "tabua", "taca", "xicara", "bandeja",
            "cesta", "ecobag", "pochete", "viseira", "meia", "sombrinha", "balanca", "regua",
            "calculadora", "bateria", "lanterna", "squeeze-termica", "squeeze"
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
        String rawName = deduplicateAdjacentWords(cleanText(input.name()));
        String reference = cleanText(input.reference());
        String category = cleanText(input.categoryName());
        String description = stripHtml(input.description());
        String characteristics = cleanText(input.characteristics());
        List<String> colors = cleanColorsLowercase(input.colors());

        String title = generateTitle(rawName, reference);
        String slug = generateSlug(rawName, reference);
        String metaDescription = generateDescription(rawName, category, description, colors, characteristics);
        return new Generated(title, metaDescription, slug);
    }

    public String generateTitle(String rawName, String rawReference) {
        String normalizedName = normalizeProductNameForTitle(deduplicateAdjacentWords(cleanText(rawName)));
        String reference = cleanText(rawReference);
        if (normalizedName.isEmpty() && reference.isEmpty()) {
            return "Brinde Corporativo Personalizado";
        }
        if (normalizedName.isEmpty()) {
            return truncateWordBoundary(reference, MAX_TITLE_LENGTH);
        }

        String commercialWord = alreadyMentionsPersonalized(normalizedName) ? "" : " " + personalizedAdjective(normalizedName);
        String suffix = reference.isEmpty() ? "" : " - " + reference;

        if (suffix.length() >= MAX_TITLE_LENGTH) {
            return truncateHard(reference, MAX_TITLE_LENGTH);
        }

        String fullWithCommercial = normalizedName + commercialWord + suffix;
        if (fullWithCommercial.length() <= MAX_TITLE_LENGTH) {
            return fullWithCommercial;
        }

        String withoutCommercial = normalizedName + suffix;
        if (withoutCommercial.length() <= MAX_TITLE_LENGTH) {
            return withoutCommercial;
        }

        int availableForName = MAX_TITLE_LENGTH - suffix.length();
        String trimmedName = truncateWordBoundary(normalizedName, availableForName);
        if (trimmedName.isEmpty()) {
            return truncateHard(reference, MAX_TITLE_LENGTH);
        }
        return trimmedName + suffix;
    }

    public String generateSlug(String rawName, String rawReference) {
        String nameSlug = toSlugPart(deduplicateAdjacentWords(cleanText(rawName)));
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
            List<String> rawColors,
            String rawCharacteristics
    ) {
        String cleanRawName = deduplicateAdjacentWords(cleanText(rawName));
        String sentenceName = normalizeProductNameForSentence(cleanRawName);
        String description = stripHtml(rawDescription);
        String characteristics = cleanText(rawCharacteristics);
        List<String> colors = cleanColorsLowercase(rawColors);
        String adjLower = personalizedAdjective(cleanRawName).toLowerCase(PT_BR);

        String baseLead;
        if (sentenceName.isEmpty()) {
            baseLead = "Brinde corporativo personalizado";
        } else if (alreadyMentionsPersonalized(sentenceName)) {
            baseLead = sentenceName;
        } else {
            baseLead = sentenceName + " " + adjLower;
        }

        String leadWithLogo = containsIgnoreCaseNormalized(baseLead, "logo")
                ? baseLead
                : baseLead + " com a logo da sua empresa";

        String corporateSentence = containsIgnoreCaseNormalized(baseLead, "brinde")
                ? "Ideal para ações corporativas e eventos."
                : "Ideal para brindes corporativos e eventos.";

        String cta = "Solicite seu orçamento!";
        String highlight = buildCommercialHighlight(colors, characteristics, description, cleanRawName);

        List<String> candidates = new ArrayList<>();
        if (!highlight.isEmpty()) {
            candidates.add(joinSentences(leadWithLogo + ".", highlight, corporateSentence, cta));
            candidates.add(joinSentences(baseLead + ".", highlight, corporateSentence, cta));
            candidates.add(joinSentences(leadWithLogo + ".", highlight, cta));
        }
        candidates.add(joinSentences(leadWithLogo + ".", corporateSentence, cta));
        candidates.add(joinSentences(baseLead + ".", corporateSentence, cta));
        candidates.add(joinSentences(leadWithLogo + ".", cta));
        candidates.add(joinSentences(baseLead + ".", cta));

        for (String candidate : candidates) {
            String deduped = deduplicateAdjacentWords(candidate);
            if (deduped.length() <= RECOMMENDED_DESCRIPTION_LENGTH) {
                return deduped;
            }
        }

        int maxLead = RECOMMENDED_DESCRIPTION_LENGTH - cta.length() - 2;
        if (maxLead > 20) {
            String trimmedLead = truncateWordBoundary(baseLead, maxLead);
            String combined = ensureEndsWithPunctuation(trimmedLead) + " " + cta;
            if (combined.length() <= RECOMMENDED_DESCRIPTION_LENGTH) {
                return combined;
            }
        }
        return truncateWordBoundary(baseLead + ". " + cta, RECOMMENDED_DESCRIPTION_LENGTH);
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

    static String normalizeProductNameForTitle(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] words = text.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(formatToken(words[i], i == 0, true));
        }
        return sb.toString();
    }

    static String normalizeProductNameForSentence(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] words = text.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(formatToken(words[i], i == 0, false));
        }
        return sb.toString();
    }

    private static String formatToken(String token, boolean isFirstWord, boolean titleCase) {
        if (token.isEmpty()) {
            return token;
        }
        if (token.contains("-") && token.length() > 1) {
            String upper = token.toUpperCase(PT_BR);
            if ("WI-FI".equals(upper)) {
                return "Wi-Fi";
            }
            if ("USB-C".equals(upper)) {
                return "USB-C";
            }
            String[] parts = token.split("-", -1);
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) joined.append('-');
                joined.append(formatSingleWord(parts[i], isFirstWord && i == 0, titleCase));
            }
            return joined.toString();
        }
        return formatSingleWord(token, isFirstWord, titleCase);
    }

    private static String formatSingleWord(String word, boolean isFirstWord, boolean titleCase) {
        if (word.isEmpty()) {
            return word;
        }
        String stripped = word.replaceAll("^[(/\\[]+|[,.;:)/\\]]+$", "");
        if (stripped.isEmpty()) {
            return word;
        }
        int startIdx = word.indexOf(stripped);
        String prefix = word.substring(0, startIdx);
        String suffix = word.substring(startIdx + stripped.length());

        String formatted = formatCoreWord(stripped, isFirstWord, titleCase);
        return prefix + formatted + suffix;
    }

    private static String formatCoreWord(String word, boolean isFirstWord, boolean titleCase) {
        String upper = word.toUpperCase(PT_BR);
        if ("WIFI".equals(upper)) {
            return "Wi-Fi";
        }
        if (TECHNICAL_ACRONYMS.contains(upper)) {
            return upper;
        }
        Matcher measurement = MEASUREMENT_TOKEN.matcher(word);
        if (measurement.matches()) {
            String number = measurement.group(1);
            String unit = measurement.group(2).toLowerCase(Locale.ROOT);
            String normalizedUnit = switch (unit) {
                case "mah" -> "mAh";
                case "gb", "tb", "mb", "kb", "w", "v", "a", "l" -> unit.toUpperCase(Locale.ROOT);
                case "hz" -> "Hz";
                case "khz" -> "kHz";
                case "mhz" -> "MHz";
                default -> unit;
            };
            return number + normalizedUnit;
        }
        String lower = word.toLowerCase(PT_BR);
        if (!titleCase) {
            return isFirstWord ? capitalize(lower) : lower;
        }
        if (!isFirstWord && LOWERCASE_CONNECTORS.contains(lower)) {
            return lower;
        }
        return capitalize(lower);
    }

    private static String capitalize(String lower) {
        if (lower.isEmpty()) {
            return lower;
        }
        return lower.substring(0, 1).toUpperCase(PT_BR) + lower.substring(1);
    }

    private String buildCommercialHighlight(List<String> colors, String characteristics, String description, String name) {
        if (!colors.isEmpty()) {
            return "Disponível em " + formatColorListPortuguese(colors) + ".";
        }
        if (!characteristics.isEmpty()) {
            String normalizedChar = normalizeProductNameForSentence(characteristics);
            String snippet = truncateWordBoundary(normalizedChar, 55);
            if (!snippet.isEmpty()) {
                return ensureEndsWithPunctuation(snippet);
            }
        }
        if (!description.isEmpty() && !containsIgnoreCaseNormalized(name, description)) {
            String firstSentence = firstMeaningfulClause(description, name);
            if (!firstSentence.isEmpty()) {
                String normalizedSnippet = normalizeProductNameForSentence(firstSentence);
                return ensureEndsWithPunctuation(truncateWordBoundary(normalizedSnippet, 58));
            }
        }
        return "";
    }

    private static String formatColorListPortuguese(List<String> colors) {
        if (colors.size() == 1) {
            return colors.getFirst();
        }
        if (colors.size() == 2) {
            return colors.get(0) + " e " + colors.get(1);
        }
        if (colors.size() == 3) {
            return colors.get(0) + ", " + colors.get(1) + " e " + colors.get(2);
        }
        return colors.get(0) + ", " + colors.get(1) + ", " + colors.get(2) + " e outras cores";
    }

    private static String firstMeaningfulClause(String description, String name) {
        String[] parts = description.split("[.!?;\\n]+");
        for (String part : parts) {
            String clean = cleanText(part);
            if (clean.length() >= 12
                    && !containsIgnoreCaseNormalized(clean, "preço unitário estimado")
                    && !containsIgnoreCaseNormalized(clean, "disponibilidade está sujeita")
                    && !containsIgnoreCaseNormalized(clean, "frete grátis")
                    && !containsIgnoreCaseNormalized(clean, "melhor preço")
                    && !containsIgnoreCaseNormalized(clean, "garantia vitalícia")
                    && !clean.equalsIgnoreCase(name)) {
                return clean;
            }
        }
        return "";
    }

    private static String deduplicateAdjacentWords(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] tokens = text.split("\\s+");
        StringBuilder sb = new StringBuilder();
        String prevNormalized = null;
        for (String token : tokens) {
            String currentNormalized = normalizeAsciiLower(token.replaceAll("[,.;:!?]+$", ""));
            if (!currentNormalized.isEmpty() && currentNormalized.equals(prevNormalized)) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(token);
            prevNormalized = currentNormalized;
        }
        return sb.toString();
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

    private static List<String> cleanColorsLowercase(List<String> colors) {
        if (colors == null || colors.isEmpty()) {
            return List.of();
        }
        var unique = new LinkedHashSet<String>();
        for (String c : colors) {
            String clean = cleanText(c).toLowerCase(PT_BR);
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
