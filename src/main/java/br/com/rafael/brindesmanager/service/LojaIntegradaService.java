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

    public record Status(boolean configured, LocalDate expiresOn, Validity validity,
                         LojaIntegradaClient.Outcome lastTest, OffsetDateTime lastTestAt) {}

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

    public Status read() {
        return read(currentUser.getCurrentCompanyId());
    }

    @Transactional
    public Status save(String token, LocalDate expiresOn) {
        long company = currentUser.getCurrentCompanyId();
        if (token == null) {
            int updated = jdbc.update("update loja_integrada_settings set expires_on = ? where company_id = ?",
                    expiresOn, company);
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o Personal Token");
            }
        } else {
            String encrypted = cipher.encrypt(token, company, 0, PURPOSE);
            jdbc.update("""
                    insert into loja_integrada_settings (company_id, encrypted_token, expires_on)
                    values (?, ?, ?)
                    on conflict (company_id) do update set encrypted_token = excluded.encrypted_token,
                        expires_on = excluded.expires_on, last_test = null, last_test_at = null
                    """, company, encrypted, expiresOn);
        }
        return read(company);
    }

    public void remove() {
        jdbc.update("delete from loja_integrada_settings where company_id = ?", currentUser.getCurrentCompanyId());
    }

    public Status test() {
        long company = currentUser.getCurrentCompanyId();
        var credential = jdbc.query("""
                select encrypted_token, expires_on from loja_integrada_settings where company_id = ?
                """, (row, index) -> new Credential(row.getString("encrypted_token"),
                row.getObject("expires_on", LocalDate.class)), company).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Salve o Personal Token antes de testar"));
        if (validity(credential.expiresOn()) == Validity.EXPIRED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A data informada para o token está vencida");
        }
        var outcome = client.test(cipher.decrypt(credential.encryptedToken(), company, 0, PURPOSE));
        int updated = jdbc.update("""
                update loja_integrada_settings set last_test = ?, last_test_at = clock_timestamp()
                where company_id = ? and encrypted_token = ? and expires_on is not distinct from cast(? as date)
                """, outcome.name(), company, credential.encryptedToken(), credential.expiresOn());
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A configuração mudou durante o teste");
        }
        return read(company);
    }

    private Status read(long company) {
        return jdbc.query("""
                select expires_on, last_test, last_test_at from loja_integrada_settings where company_id = ?
                """, (row, index) -> {
            var expiresOn = row.getObject("expires_on", LocalDate.class);
            var lastTest = row.getString("last_test");
            return new Status(true, expiresOn, validity(expiresOn),
                    lastTest == null ? null : LojaIntegradaClient.Outcome.valueOf(lastTest),
                    row.getObject("last_test_at", OffsetDateTime.class));
        }, company).stream().findFirst().orElse(new Status(false, null, Validity.NOT_CONFIGURED, null, null));
    }

    private Validity validity(LocalDate expiresOn) {
        if (expiresOn == null) return Validity.UNKNOWN;
        return expiresOn.isBefore(LocalDate.now(SAO_PAULO)) ? Validity.EXPIRED : Validity.WITHIN_DATE;
    }
}
