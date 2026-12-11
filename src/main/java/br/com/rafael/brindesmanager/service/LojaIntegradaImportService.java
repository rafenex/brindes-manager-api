package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.repository.LojaIntegradaCatalogWriteRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class LojaIntegradaImportService {
    public record Result(OffsetDateTime importedAt, int importedProducts, int importedVariants,
                         int createdCategories, int skippedExisting, int skippedConflicts, int skippedInvalid) {}

    private final CurrentUserService currentUser;
    private final SupplierService suppliers;
    private final LojaIntegradaService settings;
    private final LojaIntegradaClient client;
    private final LojaIntegradaCatalogWriteRepository catalog;
    private final NotificationService notifications;

    public Result importProducts(Long supplierId) {
        long company = currentUser.getCurrentCompanyId();
        long supplier = suppliers.requireActiveManualSupplier(company, supplierId);
        String token = settings.requireToken();
        var read = client.readCatalog(token);
        if (read.outcome() != LojaIntegradaClient.Outcome.CONNECTED) {
            ResponseStatusException exception = failure(read.outcome());
            if (notifications != null) {
                notifications.notifyIntegrationError(company, "LOJA_INTEGRADA", "IMPORT_" + read.outcome().name(), exception.getReason());
            }
            throw exception;
        }
        var result = catalog.persist(company, supplier, read.catalog());
        return new Result(result.importedAt(), result.importedProducts(), result.importedVariants(),
                result.createdCategories(), result.skippedExisting(), result.skippedConflicts(),
                result.skippedInvalid());
    }

    private static ResponseStatusException failure(LojaIntegradaClient.Outcome outcome) {
        return switch (outcome) {
            case RATE_LIMITED -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Limite de consultas da Loja Integrada atingido. Tente novamente mais tarde");
            case REJECTED -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "A Loja Integrada recusou a credencial");
            case INVALID_RESPONSE -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "A Loja Integrada retornou dados inválidos");
            default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Falha de comunicação com a Loja Integrada");
        };
    }
}
