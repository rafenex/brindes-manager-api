package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository.Summary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class XbzCatalogSyncService {
    public record Result(Summary lastSync, XbzQuotaService.Quota quota) {}

    private final XbzCatalogSyncRepository repository;
    private final XbzRequestService requests;
    private final XbzCatalogReader reader;
    private final XbzSettingsService settings;
    private final NotificationService notifications;

    public XbzCatalogSyncRepository.Operation lastOperation(long company) {
        return repository.lastOperation(company);
    }

    private void recordOutcome(long company, UUID attempt, String outcome) {
        repository.recordOutcome(company, attempt, outcome);
    }

    public Result sync(long company, long supplier) {
        settings.requireEligible(company, supplier, false);
        UUID attempt = UUID.randomUUID();
        try {
            if (!repository.acquire(company, attempt)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma sincronização XBZ em andamento");
            }
            try {
                var result = requests.download(company, supplier, reader);
                if (result.invalid()) {
                    recordOutcome(company, attempt, "INVALID_CATALOG");
                    if (notifications != null) {
                        notifications.notifyIntegrationError(company, "XBZ", "INVALID_CATALOG",
                                "A sincronização do catálogo XBZ retornou dados inválidos.");
                    }
                    throw providerError("Catálogo XBZ inválido");
                }
                if (result.outcome() == null) {
                    if (notifications != null) {
                        notifications.notifyIntegrationError(company, "XBZ", "QUOTA_EXHAUSTED",
                                "A cota diária de requisições da integração XBZ foi atingida.");
                    }
                    return new Result(null, result.quota());
                }
                if (result.outcome() != XbzClient.Outcome.CONNECTED) {
                    recordOutcome(company, attempt, result.outcome().name());
                    String message = switch (result.outcome()) {
                        case AUTHENTICATION_REJECTED -> "A XBZ recusou a autenticação";
                        case ACCESS_DENIED_OR_QUOTA -> "A XBZ recusou o acesso ou atingiu a cota externa";
                        case PROVIDER_ERROR -> "A XBZ retornou um erro";
                        default -> "Falha de comunicação com a XBZ";
                    };
                    if (notifications != null) {
                        notifications.notifyIntegrationError(company, "XBZ", result.outcome().name(), message + ".");
                    }
                    throw providerError(message);
                }
                var outcome = repository.publishWithChanges(company, supplier, attempt, result.catalog());
                Summary summary = outcome.summary();
                if (summary != null && summary.productCount() >= 500) {
                    try {
                        repository.refreshCatalogStatistics();
                    } catch (DataAccessException exception) {
                        log.warn("Não foi possível atualizar estatísticas do catálogo após a importação XBZ", exception);
                    }
                }
                recordOutcome(company, attempt, "CONNECTED");
                if (notifications != null) {
                    notifications.notifyPublishedStockChanges(company, outcome.stockTransitions());
                    notifications.notifyXbzProductsRemoved(company, outcome.removedCatalog());
                }
                return new Result(summary, result.quota());
            } finally {
                try {
                    repository.release(company, attempt);
                } catch (DataAccessException exception) {
                    log.warn("Não foi possível liberar a tentativa XBZ antes de sua expiração");
                }
            }
        } catch (DataAccessException | TransactionException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Não foi possível publicar o catálogo XBZ");
        }
    }

    private static ResponseStatusException providerError(String message) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, message);
    }
}
