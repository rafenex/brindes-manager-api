package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.NotificationCategory;
import br.com.rafael.brindesmanager.entity.NotificationSeverity;
import br.com.rafael.brindesmanager.repository.NotificationRepository;
import br.com.rafael.brindesmanager.repository.NotificationRepository.NewNotification;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.NotificationService.StockTransitionType;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NotificationServiceTest {

    @Test
    void evaluatesPublishedStockTransitionsUsing100UnitThreshold() {
        assertThat(NotificationService.evaluateStockTransition(150L, 120L)).isNull();
        assertThat(NotificationService.evaluateStockTransition(80L, 50L)).isNull();
        assertThat(NotificationService.evaluateStockTransition(100L, 100L)).isNull();
        assertThat(NotificationService.evaluateStockTransition(null, 50L)).isNull();
        assertThat(NotificationService.evaluateStockTransition(150L, null)).isNull();

        assertThat(NotificationService.evaluateStockTransition(150L, 99L))
                .isEqualTo(StockTransitionType.BELOW_THRESHOLD);
        assertThat(NotificationService.evaluateStockTransition(100L, 1L))
                .isEqualTo(StockTransitionType.BELOW_THRESHOLD);

        assertThat(NotificationService.evaluateStockTransition(50L, 0L))
                .isEqualTo(StockTransitionType.ZEROED);
        assertThat(NotificationService.evaluateStockTransition(150L, -5L))
                .isEqualTo(StockTransitionType.ZEROED);

        assertThat(NotificationService.evaluateStockTransition(0L, 200L))
                .isEqualTo(StockTransitionType.RESTOCKED);
        assertThat(NotificationService.evaluateStockTransition(-3L, 10L))
                .isEqualTo(StockTransitionType.RESTOCKED);
    }

    @Test
    void sanitizesSensitiveCredentialsFromErrorMessages() {
        String raw = "Falha de autenticação Bearer eyJhbGciOiJIUzI1NiJ9.abc token=secret123 senha:myPassword";
        String sanitized = NotificationService.sanitize(raw);
        assertThat(sanitized)
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("secret123")
                .doesNotContain("myPassword")
                .contains("[credencial oculta]");
    }

    @Test
    void emitSafelySwallowsDatabaseFailureWithoutInterruptingCaller() {
        var repo = mock(NotificationRepository.class);
        var currentUser = mock(CurrentUserService.class);
        var txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class)))
                .thenThrow(new RuntimeException("Simulated DB failure"));

        var service = new NotificationService(repo, currentUser, txManager);
        var notification = new NewNotification(
                1L, NotificationCategory.NEW_QUOTE, NotificationSeverity.INFO,
                "Novo orçamento", "Resumo", "ORDER", 10L, "/orders", false, "quote:1", Map.of()
        );

        assertThatCode(() -> service.emitSafely(notification, null)).doesNotThrowAnyException();
    }
}
