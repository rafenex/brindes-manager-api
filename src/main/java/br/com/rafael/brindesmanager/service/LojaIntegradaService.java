package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

@Service
@RequiredArgsConstructor
public class LojaIntegradaService {
    public enum Validity { NOT_CONFIGURED, UNKNOWN, WITHIN_DATE, EXPIRED }

    public record ImportSummary(OffsetDateTime importedAt, int importedProducts, int importedVariants, int skipped) {}

    public record Status(boolean configured, LocalDate expiresOn, Validity validity,
                         LojaIntegradaClient.Outcome lastTest, OffsetDateTime lastTestAt, OffsetDateTime lastConfiguredAt,
                         ImportSummary lastImport,
                         boolean managedByServer, boolean configurationIncomplete, String configurationMessage) {
        public Status(boolean configured, LocalDate expiresOn, Validity validity,
                      LojaIntegradaClient.Outcome lastTest, OffsetDateTime lastTestAt, OffsetDateTime lastConfiguredAt,
                      ImportSummary lastImport) {
            this(configured, expiresOn, validity, lastTest, lastTestAt, lastConfiguredAt, lastImport, false, false, null);
        }
    }

    private record Credential(String encryptedToken, LocalDate expiresOn) {
        @Override
        public String toString() {
            return "Loja Integrada credential";
        }
    }

    private static final ZoneId SAO_PAULO = ZoneId.of("America/Sao_Paulo");
    private static final String PURPOSE = "loja-integrada.personal-token";

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final XbzCredentialCipher cipher;
    private final LojaIntegradaClient client;
    private final NotificationService notifications;
    private final CompanyIntegrationEnvResolver envResolver;

    public Status read() {
        return read(currentUser.getCurrentCompanyId());
    }

    @Transactional
    public Status save(String token, LocalDate expiresOn) {
        long company = currentUser.getCurrentCompanyId();
        rejectIfServerManaged(company);
        if (token != null && (token.length() > 2048 || !token.matches("[!-~]+"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe um Personal Token válido e sem espaços");
        }
        if (token == null) {
            int updated = jdbc.update("update loja_integrada_settings set expires_on = ?, last_configured_at = clock_timestamp() where company_id = ?",
                    expiresOn, company);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o Personal Token");
            }
        } else {
            String encrypted = cipher.encrypt(token, company, 0, PURPOSE);
            jdbc.update("""
                    insert into loja_integrada_settings (company_id, encrypted_token, expires_on, last_configured_at)
                    values (?, ?, ?, clock_timestamp())
                    on conflict (company_id) do update set encrypted_token = excluded.encrypted_token,
                        expires_on = excluded.expires_on, last_configured_at = excluded.last_configured_at,
                        last_test = null, last_test_at = null
                    """, company, encrypted, expiresOn);
        }
        return read(company);
    }

    public void remove() {
        long company = currentUser.getCurrentCompanyId();
        rejectIfServerManaged(company);
        jdbc.update("delete from loja_integrada_settings where company_id = ?", company);
    }

    public Status test() {
        long company = currentUser.getCurrentCompanyId();
        var env = envResolver.resolveLojaIntegrada(company);
        if (env.managedByServer()) {
            if (env.isIncomplete()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, env.errorMessage());
            }
            requireValidDate(env.expiresOn());
            var outcome = client.test(env.token());
            if (outcome != LojaIntegradaClient.Outcome.CONNECTED && notifications != null) {
                notifications.notifyIntegrationError(company, "LOJA_INTEGRADA", "TEST_" + outcome.name(),
                        switch (outcome) {
                            case REJECTED -> "A Loja Integrada recusou o Personal Token configurado.";
                            case RATE_LIMITED -> "Limite de requisições da Loja Integrada atingido durante o teste.";
                            case INVALID_RESPONSE -> "A Loja Integrada retornou uma resposta inválida no teste de conexão.";
                            default -> "Falha de comunicação ao testar a integração com a Loja Integrada.";
                        });
            }
            return new Status(true, env.expiresOn(), validity(env.expiresOn()), outcome, OffsetDateTime.now(),
                    null, readLastImport(company), true, false, null);
        }
        var credential = requireCredential(company);
        var outcome = client.test(cipher.decrypt(credential.encryptedToken(), company, 0, PURPOSE));
        int updated = jdbc.update("""
                update loja_integrada_settings set last_test = ?, last_test_at = clock_timestamp()
                where company_id = ? and encrypted_token = ? and expires_on is not distinct from cast(? as date)
                """, outcome.name(), company, credential.encryptedToken(), credential.expiresOn());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A configuração mudou durante o teste");
        }
        if (outcome != LojaIntegradaClient.Outcome.CONNECTED && notifications != null) {
            notifications.notifyIntegrationError(company, "LOJA_INTEGRADA", "TEST_" + outcome.name(),
                    switch (outcome) {
                        case REJECTED -> "A Loja Integrada recusou o Personal Token configurado.";
                        case RATE_LIMITED -> "Limite de requisições da Loja Integrada atingido durante o teste.";
                        case INVALID_RESPONSE -> "A Loja Integrada retornou uma resposta inválida no teste de conexão.";
                        default -> "Falha de comunicação ao testar a integração com a Loja Integrada.";
                    });
        }
        return read(company);
    }

    /**
     * Returns the decrypted token of the current company after checking that it exists and is not expired.
     */
    public String requireToken() {
        return requireToken(currentUser.getCurrentCompanyId(), "importar");
    }

    String requireToken(String action) {
        return requireToken(currentUser.getCurrentCompanyId(), action);
    }

    String requireToken(long company, String action) {
        var env = envResolver.resolveLojaIntegrada(company);
        if (env.managedByServer()) {
            if (env.isIncomplete()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, env.errorMessage());
            }
            requireValidDate(env.expiresOn());
            return env.token();
        }
        return cipher.decrypt(requireCredential(company, action).encryptedToken(), company, 0, PURPOSE);
    }

    private void rejectIfServerManaged(long company) {
        if (envResolver.resolveLojaIntegrada(company).managedByServer()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A integração com a Loja Integrada desta empresa é configurada pelo servidor e não pode ser alterada pela tela.");
        }
    }

    private ImportSummary readLastImport(long company) {
        return jdbc.query("""
                select last_import_at, last_import_products, last_import_variants, last_import_skipped
                from loja_integrada_settings where company_id = ? and last_import_at is not null
                """, (row, index) -> new ImportSummary(
                row.getObject("last_import_at", OffsetDateTime.class),
                row.getInt("last_import_products"),
                row.getInt("last_import_variants"),
                row.getInt("last_import_skipped")), company).stream().findFirst().orElse(null);
    }

    private Credential requireCredential(long company) {
        return requireCredential(company, "importar");
    }

    private Credential requireCredential(long company, String action) {
        var credential = jdbc.query("""
                select encrypted_token, expires_on from loja_integrada_settings where company_id = ?
                """, (row, index) -> new Credential(row.getString("encrypted_token"),
                row.getObject("expires_on", LocalDate.class)), company).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "Salve o Personal Token antes de " + action));
        requireValidDate(credential.expiresOn());
        return credential;
    }

    private void requireValidDate(LocalDate expiresOn) {
        if (validity(expiresOn) == Validity.EXPIRED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A data informada para o token está vencida");
        }
    }

    public Status read(long company) {
        var env = envResolver.resolveLojaIntegrada(company);
        if (env.managedByServer()) {
            if (env.isIncomplete()) {
                return new Status(false, null, Validity.NOT_CONFIGURED, null, null, null,
                        readLastImport(company), true, true, env.errorMessage());
            }
            return new Status(true, env.expiresOn(), validity(env.expiresOn()), null, null, null,
                    readLastImport(company), true, false, null);
        }
        return jdbc.query("""
                select expires_on, last_test, last_test_at, last_configured_at,
                       last_import_at, last_import_products, last_import_variants, last_import_skipped
                from loja_integrada_settings where company_id = ?
                """, (row, index) -> {
            var expiresOn = row.getObject("expires_on", LocalDate.class);
            var lastTest = row.getString("last_test");
            var importedAt = row.getObject("last_import_at", OffsetDateTime.class);
            return new Status(true, expiresOn, validity(expiresOn),
                    lastTest == null ? null : LojaIntegradaClient.Outcome.valueOf(lastTest),
                    row.getObject("last_test_at", OffsetDateTime.class), row.getObject("last_configured_at", OffsetDateTime.class),
                    importedAt == null ? null : new ImportSummary(importedAt,
                            row.getInt("last_import_products"), row.getInt("last_import_variants"),
                            row.getInt("last_import_skipped")));
        }, company).stream().findFirst()
                .orElse(new Status(false, null, Validity.NOT_CONFIGURED, null, null, null, null));
    }

    private Validity validity(LocalDate expiresOn) {
        if (expiresOn == null) return Validity.UNKNOWN;
        return expiresOn.isBefore(LocalDate.now(SAO_PAULO)) ? Validity.EXPIRED : Validity.WITHIN_DATE;
    }
}
