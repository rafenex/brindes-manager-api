package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.service.NotificationService;
import br.com.rafael.brindesmanager.service.NotificationService.RemovedCatalogSummary;
import br.com.rafael.brindesmanager.service.NotificationService.StockTransition;
import br.com.rafael.brindesmanager.service.NotificationService.StockTransitionType;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationIntegrationTest extends SupplierIntegrationSupport {

    @Autowired
    private NotificationService notificationService;

    @Test
    void rejectsUnauthenticatedRequestsWith401() {
        var countRes = call(null, HttpMethod.GET, "/api/notifications/unread-count", null, String.class);
        assertThat(countRes.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var listRes = call(null, HttpMethod.GET, "/api/notifications", null, String.class);
        assertThat(listRes.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void isolatesCompaniesAndMaintainsPerUserReadStateAcrossAllFourCategories() {
        var adminA = register();
        long companyA = company(adminA);
        var userA = createRegularUserInSameCompany(adminA);

        var adminB = register();
        long companyB = company(adminB);

        // Emit all 4 categories for Company A (plus duplicate attempts)
        notificationService.notifyNewQuoteOrder(companyA, 501L, 9001L, "Acme Ltda");
        notificationService.notifyNewQuoteOrder(companyA, 501L, 9001L, "Acme Ltda"); // deduped

        notificationService.notifyPublishedStockChanges(companyA, List.of(
                new StockTransition(10L, "Caneca Térmica", "REF-10", 150, 80, StockTransitionType.BELOW_THRESHOLD),
                new StockTransition(11L, "Mochila Executiva", "REF-11", 40, 0, StockTransitionType.ZEROED)
        ));

        notificationService.notifyXbzProductsRemoved(companyA, new RemovedCatalogSummary(3, 1, List.of("REF-01", "REF-02")));

        notificationService.notifyIntegrationError(companyA, "GMAIL", "AUTHORIZATION_FAILED",
                "Consentimento expirado token=super-secret-xyz");
        notificationService.notifyIntegrationError(companyA, "GMAIL", "AUTHORIZATION_FAILED",
                "Consentimento expirado novamente"); // deduped within 6h window

        // Emit 1 notification for Company B
        notificationService.notifyNewQuotePending(companyB, 701L, "Beta SA", "SKU pendente");

        // Company A admin and regular user both see all 4 notifications (and zero from Company B)
        var countAdminA = call(adminA, HttpMethod.GET, "/api/notifications/unread-count", null, JsonNode.class);
        assertThat(countAdminA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(countAdminA.getBody().path("unreadCount").asLong()).isEqualTo(4L);

        var listUserA = call(userA, HttpMethod.GET, "/api/notifications?page=0&size=20", null, JsonNode.class);
        assertThat(listUserA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listUserA.getBody().path("totalElements").asLong()).isEqualTo(4L);
        assertThat(listUserA.getBody().path("unreadCount").asLong()).isEqualTo(4L);
        assertThat(listUserA.getBody().toString()).doesNotContain("super-secret-xyz");

        // Find INTEGRATION_ERROR item and verify adminOnlyAction = true
        JsonNode integrationItem = null;
        for (JsonNode item : listUserA.getBody().path("items")) {
            if ("INTEGRATION_ERROR".equals(item.path("category").asText())) {
                integrationItem = item;
                break;
            }
        }
        assertThat(integrationItem).isNotNull();
        assertThat(integrationItem.path("adminOnlyAction").asBoolean()).isTrue();
        assertThat(integrationItem.path("actionRoute").asText()).isEqualTo("/integrations");
        long notifAId = integrationItem.path("id").asLong();

        // Admin A marks 1 notification as read -> Admin A has 3 unread, User A still has 4 unread!
        var markReadRes = call(adminA, HttpMethod.PATCH, "/api/notifications/" + notifAId + "/read", null, JsonNode.class);
        assertThat(markReadRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(markReadRes.getBody().path("read").asBoolean()).isTrue();
        assertThat(markReadRes.getBody().path("unreadCount").asLong()).isEqualTo(3L);

        var countUserAAfter = call(userA, HttpMethod.GET, "/api/notifications/unread-count", null, JsonNode.class);
        assertThat(countUserAAfter.getBody().path("unreadCount").asLong()).isEqualTo(4L);

        // Admin A marks it back as unread -> 4 unread again
        var markUnreadRes = call(adminA, HttpMethod.PATCH, "/api/notifications/" + notifAId + "/unread", null, JsonNode.class);
        assertThat(markUnreadRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(markUnreadRes.getBody().path("read").asBoolean()).isFalse();
        assertThat(markUnreadRes.getBody().path("unreadCount").asLong()).isEqualTo(4L);

        // Category filter
        var xbzFiltered = call(adminA, HttpMethod.GET, "/api/notifications?category=XBZ_PRODUCT_REMOVED", null, JsonNode.class);
        assertThat(xbzFiltered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(xbzFiltered.getBody().path("totalElements").asLong()).isEqualTo(1L);
        assertThat(xbzFiltered.getBody().path("items").get(0).path("message").asText())
                .contains("3 produtos")
                .contains("1 publicado na Loja Integrada");

        // Admin A marks all as read -> Admin A has 0 unread, User A still has 4 unread
        var markAllRes = call(adminA, HttpMethod.PATCH, "/api/notifications/read-all", null, JsonNode.class);
        assertThat(markAllRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(markAllRes.getBody().path("markedCount").asInt()).isEqualTo(4);
        assertThat(markAllRes.getBody().path("unreadCount").asLong()).isEqualTo(0L);

        assertThat(call(userA, HttpMethod.GET, "/api/notifications/unread-count", null, JsonNode.class)
                .getBody().path("unreadCount").asLong()).isEqualTo(4L);

        // Cross-company isolation: Company B cannot mark Company A's notification
        var crossCompanyRes = call(adminB, HttpMethod.PATCH, "/api/notifications/" + notifAId + "/read", null, String.class);
        assertThat(crossCompanyRes.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        var listB = call(adminB, HttpMethod.GET, "/api/notifications", null, JsonNode.class);
        assertThat(listB.getBody().path("totalElements").asLong()).isEqualTo(1L);
        assertThat(listB.getBody().path("items").get(0).path("category").asText()).isEqualTo("NEW_QUOTE");
    }

    private AuthResponse createRegularUserInSameCompany(AuthResponse admin) {
        String email = "user-" + UUID.randomUUID() + "@example.test";
        var created = call(admin, HttpMethod.POST, "/api/users", Map.of(
                "name", "Vendedor Teste",
                "email", email,
                "password", "test-password",
                "role", "USER"
        ), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return http.postForObject("/api/auth/login", Map.of(
                "email", email,
                "password", "test-password"
        ), AuthResponse.class);
    }
}
