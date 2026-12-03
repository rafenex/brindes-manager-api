package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.XbzSettings;
import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.SupplierRepository;
import br.com.rafael.brindesmanager.repository.XbzSettingsRepository;
import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class XbzSettingsService {

    private static final String CNPJ = "authenticationCnpj";
    private static final String TOKEN = "token";

    public record Settings(String authenticationCnpj, boolean hasToken, Instant updatedAt,
                           XbzQuotaService.Quota quota) {
        @Override
        public String toString() {
            return "XBZ settings projection";
        }
    }

    record Credentials(String cnpj, String token) {
        @Override
        public String toString() {
            return "XBZ credentials";
        }
    }

    private final SupplierRepository suppliers;
    private final XbzSettingsRepository settings;
    private final XbzCredentialCipher cipher;
    private final XbzQuotaService quota;

    private final JdbcTemplate jdbc;

    private long provisionXbzSupplier(long company) {
        jdbc.update("""
                insert into suppliers (company_id, name, integration_type, active, created_at)
                values (?, 'XBZ', 'XBZ', true, now()) on conflict do nothing
                """, company);
        return jdbc.queryForObject("""
                select id from suppliers where company_id = ? and integration_type = 'XBZ' and active
                """, Long.class, company);
    }

    public Long supplierId(long company) {
        return jdbc.queryForList("""
                select id from suppliers where company_id = ? and integration_type = 'XBZ' and active
                """, Long.class, company).stream().findFirst().orElse(null);
    }

    @Transactional
    public Settings configure(long company, String cnpj, String token) {
        long supplier = provisionXbzSupplier(company);
        return save(company, supplier, cnpj, token);
    }

    @Transactional(readOnly = true)
    public Settings read(long companyId, long supplierId) {
        requireEligible(companyId, supplierId, false);
        return settings.findBySupplierIdAndCompanyId(supplierId, companyId)
                .map(value -> projection(value, companyId, supplierId))
                .orElseGet(() -> new Settings(null, false, null, quota.read(companyId)));
    }

    @Transactional
    public Settings save(long companyId, long supplierId, String cnpj, String token) {
        requireEligible(companyId, supplierId, true);
        if (cnpj == null || cnpj.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o CNPJ de autenticação");
        }
        XbzSettings value = settings.findBySupplierIdAndCompanyId(supplierId, companyId)
                .orElseGet(() -> new XbzSettings(supplierId, companyId));
        String encryptedToken = value.getToken();
        if (token != null && !token.isBlank()) {
            encryptedToken = cipher.encrypt(token, companyId, supplierId, TOKEN);
        }
        if (encryptedToken == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o token da XBZ");
        }
        value.update(cipher.encrypt(cnpj.strip(), companyId, supplierId, CNPJ), encryptedToken, Instant.now());
        clearLastOutcome(companyId);
        return projection(settings.save(value), companyId, supplierId);
    }

    @Transactional
    public void remove(long company) {
        Long supplier = supplierId(company);
        if (supplier == null) return;
        requireEligible(company, supplier, true);
        clearLastOutcome(company);
        jdbc.update("delete from xbz_settings where company_id = ? and supplier_id = ?", company, supplier);
    }

    private void clearLastOutcome(long company) {
        boolean syncing = jdbc.query("""
                select attempt_expires_at > clock_timestamp() from catalog_syncs where company_id = ? for update
                """, (row, index) -> row.getBoolean(1), company).contains(true);
        if (syncing) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Aguarde a sincronização XBZ antes de alterar as credenciais");
        }
        jdbc.update("update catalog_syncs set last_outcome = null, last_operation_at = null where company_id = ?", company);
    }

    Credentials prepare(long companyId, long supplierId) {
        requireEligible(companyId, supplierId, true);
        XbzSettings value = settings.findBySupplierIdAndCompanyId(supplierId, companyId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Salve a configuração XBZ antes de sincronizar"));
        return new Credentials(cipher.decrypt(value.getAuthenticationCnpj(), companyId, supplierId, CNPJ),
                cipher.decrypt(value.getToken(), companyId, supplierId, TOKEN));
    }

    void requireEligible(long companyId, long supplierId, boolean lock) {
        var match = lock
                ? suppliers.findOneByIdAndCompanyId(supplierId, companyId)
                : suppliers.findByIdAndCompanyId(supplierId, companyId);
        var supplier = match.orElseThrow(() -> new NotFoundException("Fornecedor não encontrado"));
        if (!supplier.getActive() || supplier.getIntegrationType() != SupplierIntegrationType.XBZ) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fornecedor inelegível para integração XBZ");
        }
    }

    private Settings projection(XbzSettings value, long companyId, long supplierId) {
        return new Settings(cipher.decrypt(value.getAuthenticationCnpj(), companyId, supplierId, CNPJ),
                true, value.getUpdatedAt(), quota.read(companyId));
    }
}
