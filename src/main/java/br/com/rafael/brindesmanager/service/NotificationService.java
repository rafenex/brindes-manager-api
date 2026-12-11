package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.response.NotificationMarkAllReadResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationPageResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationReadResponse;
import br.com.rafael.brindesmanager.dto.response.NotificationUnreadCountResponse;
import br.com.rafael.brindesmanager.entity.NotificationCategory;
import br.com.rafael.brindesmanager.entity.NotificationSeverity;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.NotificationRepository;
import br.com.rafael.brindesmanager.repository.NotificationRepository.NewNotification;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationService {
    public static final int LOW_STOCK_THRESHOLD = 100;
    public static final Duration INTEGRATION_DEDUP_WINDOW = Duration.ofHours(6);
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_TITLE_LENGTH = 160;
    private static final int MAX_MESSAGE_LENGTH = 600;
    private static final Pattern SENSITIVE_PATTERN = Pattern.compile(
            "(?i)(bearer\\s+[a-z0-9._~+/=-]+|token\\s*[:=]\\s*\\S+|secret\\s*[:=]\\s*\\S+|password\\s*[:=]\\s*\\S+|senha\\s*[:=]\\s*\\S+|authorization\\s*[:=]\\s*\\S+|apikey\\s*[:=]\\s*\\S+)"
    );

    private final NotificationRepository repository;
    private final CurrentUserService currentUser;
    private final PlatformTransactionManager transactionManager;

    public record StockTransition(long productId, String productName, String reference, long previousStock, long currentStock, StockTransitionType type) {}

    public enum StockTransitionType {
        ZEROED,
        RESTOCKED,
        BELOW_THRESHOLD
    }

    public record RemovedCatalogSummary(int totalProducts, int publishedProducts, List<String> sampleNames) {}

    public static StockTransitionType evaluateStockTransition(Long previousRaw, Long currentRaw) {
        if (previousRaw == null || currentRaw == null) {
            return null;
        }
        long previous = Math.max(previousRaw, 0L);
        long current = Math.max(currentRaw, 0L);
        if (previous == current) {
            return null;
        }
        if (previous > 0 && current == 0) {
            return StockTransitionType.ZEROED;
        }
        if (previous == 0 && current > 0) {
            return StockTransitionType.RESTOCKED;
        }
        if (previous >= LOW_STOCK_THRESHOLD && current > 0 && current < LOW_STOCK_THRESHOLD) {
            return StockTransitionType.BELOW_THRESHOLD;
        }
        return null;
    }

    public NotificationUnreadCountResponse unreadCount() {
        long companyId = currentUser.getCurrentCompanyId();
        long userId = currentUser.getCurrentUserId();
        return new NotificationUnreadCountResponse(repository.countUnread(companyId, userId));
    }

    public NotificationPageResponse list(NotificationCategory category, boolean unreadOnly, int page, int size) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "O parâmetro page deve ser maior ou igual a 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "O parâmetro size deve estar entre 1 e " + MAX_PAGE_SIZE);
        }
        long companyId = currentUser.getCurrentCompanyId();
        long userId = currentUser.getCurrentUserId();
        long total = repository.countFiltered(companyId, userId, category, unreadOnly);
        var items = repository.list(companyId, userId, category, unreadOnly, page, size);
        long unreadCount = repository.countUnread(companyId, userId);
        int totalPages = total == 0 ? 0 : (int) Math.ceil((double) total / size);
        return new NotificationPageResponse(items, page, size, total, totalPages, unreadCount);
    }

    @Transactional
    public NotificationReadResponse markRead(long notificationId) {
        long companyId = currentUser.getCurrentCompanyId();
        long userId = currentUser.getCurrentUserId();
        if (!repository.existsForCompany(companyId, notificationId)) {
            throw new NotFoundException("Notificação não encontrada");
        }
        OffsetDateTime readAt = repository.markRead(notificationId, userId);
        long unreadCount = repository.countUnread(companyId, userId);
        return new NotificationReadResponse(notificationId, true, readAt, unreadCount);
    }

    @Transactional
    public NotificationReadResponse markUnread(long notificationId) {
        long companyId = currentUser.getCurrentCompanyId();
        long userId = currentUser.getCurrentUserId();
        if (!repository.existsForCompany(companyId, notificationId)) {
            throw new NotFoundException("Notificação não encontrada");
        }
        repository.markUnread(notificationId, userId);
        long unreadCount = repository.countUnread(companyId, userId);
        return new NotificationReadResponse(notificationId, false, null, unreadCount);
    }

    @Transactional
    public NotificationMarkAllReadResponse markAllRead(NotificationCategory category) {
        long companyId = currentUser.getCurrentCompanyId();
        long userId = currentUser.getCurrentUserId();
        int marked = repository.markAllRead(companyId, userId, category);
        long unreadCount = repository.countUnread(companyId, userId);
        return new NotificationMarkAllReadResponse(marked, unreadCount);
    }

    public void notifyNewQuoteReceived(long companyId, long quoteId, String customerName) {
        String customerPart = (customerName == null || customerName.isBlank()) ? "" : " de " + customerName.strip();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("quoteId", quoteId);
        metadata.put("quoteStatus", "RECEIVED");
        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.NEW_QUOTE,
                NotificationSeverity.INFO,
                "Novo orçamento recebido",
                "Novo orçamento recebido da Loja Integrada" + customerPart + ".",
                "STORE_QUOTE",
                quoteId,
                "/quotes",
                false,
                "quote:" + quoteId,
                metadata
        ), null);
    }

    public void notifyNewQuoteOrder(long companyId, long quoteId, long orderId, String customerName) {
        String customerPart = (customerName == null || customerName.isBlank()) ? "" : " de " + customerName.strip();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("quoteId", quoteId);
        metadata.put("orderId", orderId);
        metadata.put("quoteStatus", "CONVERTED");
        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.NEW_QUOTE,
                NotificationSeverity.INFO,
                "Novo orçamento recebido",
                "Orçamento da Loja Integrada" + customerPart + " vinculado ao Pedido #" + orderId + ".",
                "STORE_QUOTE",
                quoteId,
                "/quotes",
                false,
                "quote:" + quoteId,
                metadata
        ), null);
    }

    public void notifyNewQuotePending(long companyId, long quoteId, String customerName, String reason) {
        String customerPart = (customerName == null || customerName.isBlank()) ? "" : " (" + customerName.strip() + ")";
        String detail = (reason == null || reason.isBlank()) ? "Consulte os dados na página de Orçamentos." : reason.strip();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("quoteId", quoteId);
        metadata.put("quoteStatus", "PENDING");
        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.NEW_QUOTE,
                NotificationSeverity.WARNING,
                "Novo orçamento recebido",
                "Solicitação da Loja Integrada" + customerPart + ": " + detail,
                "STORE_QUOTE",
                quoteId,
                "/quotes",
                false,
                "quote:" + quoteId,
                metadata
        ), null);
    }

    public void notifyPublishedStockChanges(long companyId, List<StockTransition> transitions) {
        if (transitions == null || transitions.isEmpty()) {
            return;
        }
        long zeroed = transitions.stream().filter(t -> t.type() == StockTransitionType.ZEROED).count();
        long below = transitions.stream().filter(t -> t.type() == StockTransitionType.BELOW_THRESHOLD).count();
        long restocked = transitions.stream().filter(t -> t.type() == StockTransitionType.RESTOCKED).count();

        NotificationSeverity severity = (zeroed > 0 || below > 0) ? NotificationSeverity.WARNING : NotificationSeverity.INFO;
        long distinctProducts = transitions.stream().map(StockTransition::productId).distinct().count();
        String title = distinctProducts == 1
                ? "Alteração de estoque em produto publicado"
                : "Alteração de estoque em " + distinctProducts + " produtos publicados";

        StringBuilder summary = new StringBuilder();
        if (zeroed > 0) {
            summary.append(zeroed).append(zeroed == 1 ? " variação zerou" : " variações zeraram");
        }
        if (below > 0) {
            if (!summary.isEmpty()) summary.append("; ");
            summary.append(below).append(below == 1 ? " caiu abaixo de " : " caíram abaixo de ")
                    .append(LOW_STOCK_THRESHOLD).append(" un.");
        }
        if (restocked > 0) {
            if (!summary.isEmpty()) summary.append("; ");
            summary.append(restocked).append(restocked == 1 ? " voltou a ter estoque" : " voltaram a ter estoque");
        }

        List<String> samples = transitions.stream()
                .map(t -> (t.reference() != null && !t.reference().isBlank()) ? t.reference() : t.productName())
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .limit(3)
                .toList();
        if (!samples.isEmpty()) {
            summary.append(". Itens: ").append(String.join(", ", samples));
            if (distinctProducts > samples.size()) {
                summary.append(" e outros");
            }
            summary.append(".");
        } else {
            summary.append(".");
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("productCount", distinctProducts);
        metadata.put("zeroedCount", zeroed);
        metadata.put("belowThresholdCount", below);
        metadata.put("restockedCount", restocked);
        metadata.put("threshold", LOW_STOCK_THRESHOLD);
        metadata.put("samples", samples);

        Long resourceId = distinctProducts == 1 ? transitions.getFirst().productId() : null;
        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.PUBLISHED_STOCK_CHANGE,
                severity,
                title,
                summary.toString(),
                "PRODUCT",
                resourceId,
                "/products",
                false,
                null,
                metadata
        ), null);
    }

    public void notifyXbzProductsRemoved(long companyId, RemovedCatalogSummary removed) {
        if (removed == null || removed.totalProducts() <= 0) {
            return;
        }
        int total = removed.totalProducts();
        int published = Math.max(0, removed.publishedProducts());
        NotificationSeverity severity = published > 0 ? NotificationSeverity.WARNING : NotificationSeverity.INFO;
        String title = total == 1
                ? "1 produto removido do catálogo XBZ"
                : total + " produtos removidos do catálogo XBZ";

        StringBuilder msg = new StringBuilder();
        msg.append(total == 1
                ? "1 produto deixou de constar na sincronização do catálogo XBZ"
                : total + " produtos deixaram de constar na sincronização do catálogo XBZ");
        if (published > 0) {
            msg.append(" (").append(published)
                    .append(published == 1 ? " publicado na Loja Integrada)" : " publicados na Loja Integrada)");
        } else {
            msg.append(" (nenhum publicado na Loja Integrada)");
        }
        if (removed.sampleNames() != null && !removed.sampleNames().isEmpty()) {
            msg.append(". Exemplos: ").append(String.join(", ", removed.sampleNames().stream().limit(3).toList()));
            if (total > Math.min(3, removed.sampleNames().size())) {
                msg.append(" e outros");
            }
        }
        msg.append(".");

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("removedCount", total);
        metadata.put("publishedRemovedCount", published);
        metadata.put("samples", removed.sampleNames() == null ? List.of() : removed.sampleNames().stream().limit(5).toList());

        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.XBZ_PRODUCT_REMOVED,
                severity,
                title,
                msg.toString(),
                "CATALOG",
                null,
                "/products",
                false,
                null,
                metadata
        ), null);
    }

    public void notifyIntegrationError(long companyId, String provider, String errorCode, String friendlyMessage) {
        String normalizedProvider = (provider == null || provider.isBlank()) ? "INTEGRACAO" : provider.strip().toUpperCase();
        String normalizedCode = (errorCode == null || errorCode.isBlank()) ? "GENERIC_ERROR" : errorCode.strip().toUpperCase();
        String providerLabel = switch (normalizedProvider) {
            case "XBZ" -> "XBZ";
            case "GMAIL" -> "Gmail";
            case "LOJA_INTEGRADA" -> "Loja Integrada";
            default -> normalizedProvider;
        };
        String dedupKey = "integration:" + normalizedProvider + ":" + normalizedCode;
        String safeMessage = sanitize(friendlyMessage == null || friendlyMessage.isBlank()
                ? "Ocorreu uma falha na integração " + providerLabel + ". Verifique a configuração."
                : friendlyMessage);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("provider", normalizedProvider);
        metadata.put("errorCode", normalizedCode);

        emitSafely(new NewNotification(
                companyId,
                NotificationCategory.INTEGRATION_ERROR,
                NotificationSeverity.ERROR,
                "Problema na integração " + providerLabel,
                safeMessage,
                "INTEGRATION",
                null,
                "/integrations",
                true,
                dedupKey,
                metadata
        ), INTEGRATION_DEDUP_WINDOW);
    }

    public void emitSafely(NewNotification notification, Duration dedupWindow) {
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(status -> {
                if (notification.dedupKey() != null && repository.existsByDedupKey(notification.companyId(), notification.dedupKey(), dedupWindow)) {
                    return;
                }
                NewNotification sanitized = new NewNotification(
                        notification.companyId(),
                        notification.category(),
                        notification.severity(),
                        truncate(sanitize(notification.title()), MAX_TITLE_LENGTH),
                        truncate(sanitize(notification.message()), MAX_MESSAGE_LENGTH),
                        notification.resourceType(),
                        notification.resourceId(),
                        notification.actionRoute(),
                        notification.adminOnlyAction(),
                        truncate(notification.dedupKey(), 160),
                        notification.metadata()
                );
                repository.insert(sanitized);
            });
        } catch (RuntimeException exception) {
            log.warn("Falha ao registrar notificação category={} company_id={}: {}",
                    notification.category(), notification.companyId(), exception.getClass().getSimpleName());
        }
    }

    static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        return SENSITIVE_PATTERN.matcher(text.strip()).replaceAll("[credencial oculta]");
    }

    private static String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength - 1) + "…";
    }
}
