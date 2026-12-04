package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.LojaIntegradaService;
import br.com.rafael.brindesmanager.service.XbzCatalogSyncService;
import br.com.rafael.brindesmanager.service.XbzSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api/integrations")
@RequiredArgsConstructor
public class IntegrationStatusController {
    private final CurrentUserService user;
    private final XbzSettingsService xbz;
    private final XbzCatalogSyncRepository repository;
    private final XbzCatalogSyncService sync;
    private final LojaIntegradaService loja;

    record XbzStatus(Long supplierId, XbzSettingsService.Settings settings,
                     XbzCatalogSyncRepository.Summary lastSync, XbzCatalogSyncRepository.Operation lastOperation) {}

    @GetMapping("/xbz")
    ResponseEntity<XbzStatus> xbzStatus() {
        long company = user.getCurrentCompanyId();
        Long supplier = xbz.supplierId(company);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new XbzStatus(
                supplier, supplier == null ? null : xbz.read(company, supplier),
                repository.summary(company), sync.lastOperation(company)));
    }

    @PutMapping("/xbz")
    ResponseEntity<XbzStatus> configureXbz(@RequestBody XbzSettingsController.UpdateSettings input) {
        xbz.configure(user.getCurrentCompanyId(), input.authenticationCnpj(), input.token());
        return xbzStatus();
    }

    @DeleteMapping("/xbz")
    ResponseEntity<Void> removeXbz() {
        xbz.remove(user.getCurrentCompanyId());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/warnings")
    ResponseEntity<List<String>> warnings() {
        long company = user.getCurrentCompanyId();
        var warnings = new ArrayList<String>();
        var operation = sync.lastOperation(company);
        if (operation != null && !"CONNECTED".equals(operation.outcome())) {
            warnings.add("A última sincronização XBZ falhou. Consulte Integrações.");
        }
        var lojaStatus = loja.read(company);
        if (lojaStatus.validity() == LojaIntegradaService.Validity.EXPIRED) {
            warnings.add("O Personal Token da Loja Integrada expirou.");
        } else {
            String warning = switch (lojaStatus.lastTest()) {
                case UNAVAILABLE -> "Falha de comunicação conhecida com a Loja Integrada.";
                case INVALID_RESPONSE -> "A Loja Integrada retornou dados inválidos.";
                case REJECTED -> "A Loja Integrada recusou a credencial.";
                case RATE_LIMITED -> "O limite de consultas da Loja Integrada foi atingido.";
                case CONNECTED -> null;
                case null -> null;
            };
            if (warning != null) warnings.add(warning);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(warnings);
    }
}
