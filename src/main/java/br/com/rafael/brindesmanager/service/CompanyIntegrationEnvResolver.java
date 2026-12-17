package br.com.rafael.brindesmanager.service;

import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Resolves XBZ and Loja Integrada credentials per company and per integration from backend environment variables
 * using a stable company code suffix (e.g., XBZ_CNPJ_DVR, XBZ_API_KEY_DVR, LOJA_INTEGRADA_TOKEN_DVR).
 *
 * Strict non-mixing rule:
 * - If any variable for an integration is defined for the company's code, ONLY env variables are used for that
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

    public record LojaEnvResolution(boolean managedByServer, boolean complete, String token, LocalDate expiresOn, String errorMessage) {
        public static LojaEnvResolution notManaged() {
            return new LojaEnvResolution(false, false, null, null, null);
        }

        public static LojaEnvResolution complete(String token, LocalDate expiresOn) {
            return new LojaEnvResolution(true, true, token, expiresOn, null);
        }

        public static LojaEnvResolution incomplete(String message) {
            return new LojaEnvResolution(true, false, null, null, message);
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

    public LojaEnvResolution resolveLojaIntegrada(long companyId) {
        String code = findCompanyCode(companyId);
        if (code == null) {
            return LojaEnvResolution.notManaged();
        }
        String tokenKey = "LOJA_INTEGRADA_TOKEN_" + code;
        String expiresKey = "LOJA_INTEGRADA_TOKEN_EXPIRES_ON_" + code;
        String token = trimmedProperty(tokenKey);
        String expiresRaw = trimmedProperty(expiresKey);

        if (token == null && expiresRaw == null) {
            return LojaEnvResolution.notManaged();
        }
        if (token == null) {
            return LojaEnvResolution.incomplete(
                    "Configuração Loja Integrada incompleta no servidor: defina a variável " + tokenKey + ".");
        }
        LocalDate expiresOn = null;
        if (expiresRaw != null) {
            try {
                expiresOn = LocalDate.parse(expiresRaw);
            } catch (DateTimeParseException ex) {
                return LojaEnvResolution.incomplete(
                        "Configuração Loja Integrada inválida no servidor: " + expiresKey + " deve estar no formato AAAA-MM-DD.");
            }
        }
        return LojaEnvResolution.complete(token, expiresOn);
    }

    private String trimmedProperty(String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
