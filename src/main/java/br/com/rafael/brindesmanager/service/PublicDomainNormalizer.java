package br.com.rafael.brindesmanager.service;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared normalization for company public catalog domains and branding colors.
 * Uses the exact same normalization rule on registration (SUPER_ADMIN) and on lookup (public catalog):
 * lowercase, without scheme, path, port, or leading "www.".
 */
public final class PublicDomainNormalizer {

    private static final Pattern HOST_PATTERN = Pattern.compile(
            "^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$"
    );
    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private PublicDomainNormalizer() {}

    public static String normalizeDomain(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return null;
        }
        // Take first host when X-Forwarded-Host has comma-separated proxies
        int comma = value.indexOf(',');
        if (comma >= 0) {
            value = value.substring(0, comma).trim();
        }
        if (value.startsWith("https://")) {
            value = value.substring("https://".length());
        } else if (value.startsWith("http://")) {
            value = value.substring("http://".length());
        }
        int slash = value.indexOf('/');
        if (slash >= 0) {
            value = value.substring(0, slash);
        }
        int colon = value.indexOf(':');
        if (colon >= 0) {
            value = value.substring(0, colon);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.startsWith("www.")) {
            value = value.substring(4);
        }
        if (value.isEmpty() || value.length() > 255 || !HOST_PATTERN.matcher(value).matches()) {
            return null;
        }
        return value;
    }

    public static String normalizeHexColor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (!HEX_COLOR_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }
}
