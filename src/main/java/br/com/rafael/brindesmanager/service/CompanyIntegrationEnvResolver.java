package br.com.rafael.brindesmanager.service;

import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Resolves XBZ credentials per company from backend environment variables
 * using a stable company code suffix (e.g., XBZ_CNPJ_DVR, XBZ_API_KEY_DVR).
 *
 * Strict non-mixing rule:
 * - If any variable for XBZ is defined for the company's code, ONLY env variables are used for that
 *   integration (never combined with DB credentials). Missing required variables signal incomplete configuration.
 * - DB credentials are used as fallback ONLY when no env variable is defined for that company's integration.
 */
@Service
@RequiredArgsConstructor
public class CompanyIntegrationEnvResolver {

    public static final Pattern VALID_CODE_PATTERN = Pattern.compile("^[A-Z0-9_]{2,32}$");

    public record CompanyCode(long companyId, String code) {}

    public record XbzEnvResolution(boolean managedByServer, boolean complete, String cnpj, String apiKey, String errorMessage) {
        public static XbzEnvResolution notManaged() {
            return new XbzEnvResolution(false, false, null, null, null);
        }

        public static XbzEnvResolution complete(String cnpj, String apiKey) {
            return new XbzEnvResolution(true, true, cnpj, apiKey, null);
        }

        public static XbzEnvResolution incomplete(String message) {
            return new XbzEnvResolution(true, false, null, null, message);
        }

        public boolean isIncomplete() {
            return managedByServer && !complete;
        }
    }

    private final Environment environment;
    private final JdbcTemplate jdbc;

    public static String normalizeCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    public String findCompanyCode(long companyId) {
        return jdbc.queryForList("select code from companies where id = ? and active = true", String.class, companyId)
                .stream()
                .map(CompanyIntegrationEnvResolver::normalizeCode)
                .filter(code -> code != null && VALID_CODE_PATTERN.matcher(code).matches())
                .findFirst()
                .orElse(null);
    }

    public List<CompanyCode> findActiveCompaniesWithCode() {
        return jdbc.query("""
                select id, code from companies
                where active = true and code is not null and btrim(code) <> ''
                order by id
                """, (rs, rowNum) -> new CompanyCode(rs.getLong("id"), normalizeCode(rs.getString("code"))))
                .stream()
                .filter(item -> item.code() != null && VALID_CODE_PATTERN.matcher(item.code()).matches())
                .toList();
    }

    public XbzEnvResolution resolveXbz(long companyId) {
        String code = findCompanyCode(companyId);
        if (code == null) {
            return XbzEnvResolution.notManaged();
        }
        String cnpjKey = "XBZ_CNPJ_" + code;
        String apiKeyKey = "XBZ_API_KEY_" + code;
        String cnpj = trimmedProperty(cnpjKey);
        String apiKey = trimmedProperty(apiKeyKey);

        if (cnpj == null && apiKey == null) {
            return XbzEnvResolution.notManaged();
        }
        if (cnpj == null) {
            return XbzEnvResolution.incomplete(
                    "Configuração XBZ incompleta no servidor: defina a variável " + cnpjKey + ".");
        }
        if (apiKey == null) {
            return XbzEnvResolution.incomplete(
                    "Configuração XBZ incompleta no servidor: defina a variável " + apiKeyKey + ".");
        }
        return XbzEnvResolution.complete(cnpj, apiKey);
    }

    private String trimmedProperty(String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
