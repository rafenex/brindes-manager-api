package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.XbzSettings;
import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.SupplierRepository;
import br.com.rafael.brindesmanager.repository.XbzSettingsRepository;
import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class XbzSettingsService {

    private static final String CNPJ = "authenticationCnpj";
    private static final String TOKEN = "token";

    public record Settings(String authenticationCnpj, boolean hasToken, XbzQuotaService.Quota quota) {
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

    @Transactional(readOnly = true)
    public Settings read(long companyId, long supplierId) {
        requireEligible(companyId, supplierId, false);
        return settings.findBySupplierIdAndCompanyId(supplierId, companyId)
                .map(value -> projection(value, companyId, supplierId))
                .orElseGet(() -> new Settings(null, false, quota.read(companyId)));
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
        return projection(settings.save(value), companyId, supplierId);
    }

    Credentials prepare(long companyId, long supplierId) {
        requireEligible(companyId, supplierId, true);
        XbzSettings value = settings.findBySupplierIdAndCompanyId(supplierId, companyId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Salve a configuração XBZ antes de testar"));
        return new Credentials(cipher.decrypt(value.getAuthenticationCnpj(), companyId, supplierId, CNPJ),
                cipher.decrypt(value.getToken(), companyId, supplierId, TOKEN));
    }

    private void requireEligible(long companyId, long supplierId, boolean lock) {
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
                true, quota.read(companyId));
    }
}
