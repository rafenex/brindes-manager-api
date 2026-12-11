package br.com.rafael.brindesmanager.order;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OrderFollowUpIntegrationTest extends CatalogIntegrationSupport {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Sao_Paulo");

    @Test
    void tracksSentTodayOverdueCompletedRescheduledAutoClosedAndCompanyIsolatedFollowUps() {
        var companyA = fixture();
        var companyB = fixture();

        long variantA = createProduct(companyA, "FUP-A1", "Caneta Follow-up A", new BigDecimal("5.00"), "Canetas")
                .path("id").asLong();
        long variantB = createProduct(companyB, "FUP-B1", "Caneta Follow-up B", new BigDecimal("5.00"), "Canetas")
                .path("id").asLong();

        // Set customer phone on company A customer
        jdbc.update("update customers set phone = '11 98888-7777' where id = ?", companyA.customer());

        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        LocalDate yesterday = today.minusDays(1);
        LocalDate tomorrow = today.plusDays(2);

        long overdueOrderId = createOrder(companyA, variantA);
        long todayOrderId = createOrder(companyA, variantA);
        long futureOrderId = createOrder(companyA, variantA);
        long autoCloseOrderId = createOrder(companyA, variantA);
        long otherCompanyOrderId = createOrder(companyB, variantB);

        // 1. Mark as SENT + schedule overdue, today, future, and another company's overdue
        var overdueResp = call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + overdueOrderId + "/follow-up",
                Map.of("markAsSent", true, "followUpDate", yesterday.toString()));
        assertThat(overdueResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(overdueResp.getBody().path("status").asText()).isEqualTo("SENT");
        assertThat(overdueResp.getBody().path("sentAt").isNull()).isFalse();
        assertThat(overdueResp.getBody().path("followUpDate").asText()).isEqualTo(yesterday.toString());
        assertThat(overdueResp.getBody().path("customerPhone").asText()).isEqualTo("11 98888-7777");

        assertThat(call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + todayOrderId + "/follow-up",
                Map.of("markAsSent", true, "followUpDate", today.toString())).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + futureOrderId + "/follow-up",
                Map.of("markAsSent", true, "followUpDate", tomorrow.toString())).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + autoCloseOrderId + "/follow-up",
                Map.of("markAsSent", true, "followUpDate", today.toString())).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(companyB.token(), HttpMethod.PATCH, "/api/orders/" + otherCompanyOrderId + "/follow-up",
                Map.of("markAsSent", true, "followUpDate", yesterday.toString())).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 2. Dashboard follow-ups for company A: 1 overdue, 2 today; future and company B excluded
        var summaryA = call(companyA.token(), HttpMethod.GET, "/api/orders/follow-ups", null);
        assertThat(summaryA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(summaryA.getBody().path("overdueCount").asInt()).isEqualTo(1);
        assertThat(summaryA.getBody().path("todayCount").asInt()).isEqualTo(2);
        assertThat(summaryA.getBody().path("overdue").get(0).path("orderId").asLong()).isEqualTo(overdueOrderId);
        assertThat(summaryA.getBody().path("overdue").get(0).path("customerPhone").asText()).isEqualTo("11 98888-7777");
        assertThat(summaryA.getBody().path("today").findValuesAsText("orderId"))
                .containsExactlyInAnyOrder(String.valueOf(todayOrderId), String.valueOf(autoCloseOrderId));

        // Multi-tenant isolation: company B cannot complete or reschedule company A's order
        assertThat(call(companyB.token(), HttpMethod.POST, "/api/orders/" + overdueOrderId + "/follow-up/complete", null)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(companyB.token(), HttpMethod.PATCH, "/api/orders/" + overdueOrderId + "/follow-up",
                Map.of("followUpDate", tomorrow.toString())).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 3. Complete todayOrderId -> stays SENT, followUpCompletedAt set, removed from today list
        var completed = call(companyA.token(), HttpMethod.POST, "/api/orders/" + todayOrderId + "/follow-up/complete", null);
        assertThat(completed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(completed.getBody().path("status").asText()).isEqualTo("SENT");
        assertThat(completed.getBody().path("followUpCompletedAt").isNull()).isFalse();

        // 4. Reschedule overdueOrderId to tomorrow -> removed from overdue list
        var rescheduled = call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + overdueOrderId + "/follow-up",
                Map.of("followUpDate", tomorrow.toString()));
        assertThat(rescheduled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rescheduled.getBody().path("followUpDate").asText()).isEqualTo(tomorrow.toString());
        assertThat(rescheduled.getBody().path("followUpCompletedAt").isNull()).isTrue();

        // 5. Approving autoCloseOrderId automatically closes its pending follow-up
        var approved = call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + autoCloseOrderId + "/status",
                Map.of("status", "APPROVED"));
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody().path("followUpCompletedAt").isNull()).isFalse();

        // 6. Company A now has 0 overdue and 0 today
        var emptySummaryA = call(companyA.token(), HttpMethod.GET, "/api/orders/follow-ups", null);
        assertThat(emptySummaryA.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptySummaryA.getBody().path("overdueCount").asInt()).isEqualTo(0);
        assertThat(emptySummaryA.getBody().path("todayCount").asInt()).isEqualTo(0);

        // 7. Re-scheduling a completed follow-up to today brings it back into today list
        var reopenedFollowUp = call(companyA.token(), HttpMethod.PATCH, "/api/orders/" + todayOrderId + "/follow-up",
                Map.of("followUpDate", today.toString()));
        assertThat(reopenedFollowUp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reopenedFollowUp.getBody().path("followUpCompletedAt").isNull()).isTrue();

        var afterReopen = call(companyA.token(), HttpMethod.GET, "/api/orders/follow-ups", null);
        assertThat(afterReopen.getBody().path("todayCount").asInt()).isEqualTo(1);
        assertThat(afterReopen.getBody().path("today").get(0).path("orderId").asLong()).isEqualTo(todayOrderId);

        // Company B still sees only its own overdue order
        var summaryB = call(companyB.token(), HttpMethod.GET, "/api/orders/follow-ups", null);
        assertThat(summaryB.getBody().path("overdueCount").asInt()).isEqualTo(1);
        assertThat(summaryB.getBody().path("overdue").get(0).path("orderId").asLong()).isEqualTo(otherCompanyOrderId);
    }

    private long createOrder(Fixture fixture, long variantId) {
        var response = call(fixture.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", fixture.customer(),
                "items", List.of(Map.of("productId", variantId, "quantity", 10, "unitPrice", new BigDecimal("5.00")))
        ));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        return body.path("id").asLong();
    }
}
