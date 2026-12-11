package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@TestPropertySource(properties = {
        "APP_GMAIL_CALLBACK_URI=https://manager.dvrbrindes.com.br/api/integrations/gmail/oauth/callback",
        "APP_GMAIL_UI_URL=https://manager.dvrbrindes.com.br/integrations",
        "APP_GMAIL_AUTO_SYNC_ENABLED=false",
        "server.forward-headers-strategy=framework"
})
class GmailQuoteIntegrationTest extends CatalogIntegrationSupport {
    private static final String SETTINGS = "/api/integrations/gmail";
    private static final String QUOTES_API = "/api/quotes";
    private static final String LEGACY_IMPORTS = "/api/orders/imports";
    private static final String SENDER = "ordens@loja.example";
    private final List<Long> cleanup = new ArrayList<>();
    @Autowired ObjectMapper json;
    @Autowired GmailIntegrationService integration;
    @Autowired StoreQuoteService storeQuotes;
    @MockitoBean GmailClient gmail;

    @AfterEach
    void clearQuotes() {
        for (long company : cleanup) {
            jdbc.update("delete from notifications where company_id=?", company);
            jdbc.update("delete from gmail_ignored_messages where company_id=?", company);
            jdbc.update("delete from store_quotes where company_id=?", company);
            jdbc.update("delete from gmail_settings where company_id=?", company);
            jdbc.update("delete from loja_publication_variants where company_id=?", company);
            jdbc.update("delete from loja_publications where company_id=?", company);
        }
    }

    @Test
    void separatesQuotesFromOrdersPreventsReimportAndEnforcesOneOrderPerQuote() throws Exception {
        var owner = fixture();
        var other = fixture();
        cleanup.add(owner.company());
        cleanup.add(other.company());
        long otherVariant = createProduct(other, "OTHER-001", "Squeeze", new BigDecimal("8.00"), "Squeezes").path("id").asLong();
        long variant = createProduct(owner, "01234A-AZC", "Caneca", new BigDecimal("5.00"), "Canecas").path("id").asLong();
        long product = jdbc.queryForObject("select product_id from catalog_variants where id=?", Long.class, variant);
        jdbc.update("insert into loja_publications(company_id,product_id,external_id,status) values (?,?,91,'PUBLISHED')",
                owner.company(), product);
        jdbc.update("insert into loja_publication_variants(company_id,product_id,variant_id,external_id) values (?,?,?,91)",
                owner.company(), product, variant);
        jdbc.update("update customers set email=? where id=?", "cliente@example.test", owner.customer());

        // Configure & authorize Gmail OAuth
        assertThat(call(owner.token(), HttpMethod.PUT, SETTINGS, Map.of("clientId", "fake-client",
                "clientSecret", "fake-secret", "sender", SENDER, "automatic", true)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(other.token(), HttpMethod.GET, SETTINGS, null).getBody().path("configured").asBoolean()).isFalse();
        assertThat(call(asRegularUser(other.user()), HttpMethod.GET, SETTINGS, null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        headers.set("X-Forwarded-Proto", "https");
        var start = http.exchange(SETTINGS + "/oauth/start", HttpMethod.POST, new HttpEntity<>(headers), JsonNode.class);
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
        var query = UriComponentsBuilder.fromUriString(start.getBody().path("url").asText()).build().getQueryParams();
        String state = query.getFirst("state");
        String cookie = start.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0].split("=", 2)[1];

        when(gmail.token(eq("fake-client"), eq("fake-secret"), eq("authorization_code"), eq("test-code"), anyString(), eq(cookie)))
                .thenReturn(json.createObjectNode().put("access_token", "short-lived").put("refresh_token", "refresh")
                        .put("expires_in", 1).put("scope", GmailIntegrationService.SCOPE));
        when(gmail.read("short-lived", "profile", null, null))
                .thenReturn(json.createObjectNode().put("emailAddress", "caixa@example.test"));
        var callbackHeaders = new HttpHeaders();
        callbackHeaders.set("X-Forwarded-Proto", "https");
        callbackHeaders.set(HttpHeaders.COOKIE, "gmail_oauth_browser=" + cookie);
        var callback = http.exchange(SETTINGS + "/oauth/callback?state={state}&code=test-code",
                HttpMethod.GET, new HttpEntity<>(callbackHeaders), Void.class, state);
        assertThat(callback.getStatusCode()).isEqualTo(HttpStatus.SEE_OTHER);

        // Seed an ignored old message id (simulating pre-migration deleted quote)
        jdbc.update("insert into gmail_ignored_messages(company_id,mailbox,message_id) values (?,'caixa@example.test','gmail-ignored-old')",
                owner.company());

        when(gmail.token("fake-client", "fake-secret", "refresh_token", "refresh", null, null))
                .thenReturn(json.createObjectNode().put("access_token", "renewed").put("expires_in", 3600));
        var listing = json.createObjectNode();
        var messages = listing.putArray("messages");
        messages.addObject().put("id", "gmail-ignored-old");
        messages.addObject().put("id", "gmail-1");
        when(gmail.read(eq("renewed"), eq("messages"), contains(SENDER), isNull())).thenReturn(listing);
        String body = "Nome: Pessoa Fictícia\nOrçamento em texto livre";
        String html;
        try (var fixture = getClass().getResourceAsStream("/gmail/loja-integrada-orcamento.html")) {
            html = new String(fixture.readAllBytes(), StandardCharsets.UTF_8);
        }
        when(gmail.read("renewed", "messages/gmail-1", null, null)).thenReturn(message(body, html));

        // Sync imports ONLY gmail-1 (skips gmail-ignored-old!) and does NOT auto-create CustomerOrder
        assertThat(call(owner.token(), HttpMethod.POST, SETTINGS + "/sync", null).getBody().path("imported").asInt()).isEqualTo(1);
        verify(gmail, never()).read("renewed", "messages/gmail-ignored-old", null, null);
        assertThat(call(owner.token(), HttpMethod.GET, "/api/orders", null).getBody()).isEmpty();

        // Notification targets /quotes
        var notifPage = call(owner.token(), HttpMethod.GET, "/api/notifications?category=NEW_QUOTE", null).getBody();
        assertThat(notifPage.path("items")).hasSize(1);
        assertThat(notifPage.path("items").get(0).path("actionRoute").asText()).isEqualTo("/quotes");

        // Quote appears in /api/quotes as unread, immutable, isolated per company
        var quotesList = call(owner.token(), HttpMethod.GET, QUOTES_API, null).getBody();
        assertThat(quotesList).hasSize(1);
        long quoteId = quotesList.get(0).path("id").asLong();
        assertThat(quotesList.get(0).path("unread").asBoolean()).isTrue();
        assertThat(quotesList.get(0).path("orderId").isNull()).isTrue();
        assertThat(call(other.token(), HttpMethod.GET, QUOTES_API + "/" + quoteId, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Unread count endpoint reflects quotes
        var counts = call(owner.token(), HttpMethod.GET, QUOTES_API + "/unread-count", null).getBody();
        assertThat(counts.path("unreadCount").asLong()).isEqualTo(1L);
        assertThat(counts.path("totalCount").asLong()).isEqualTo(1L);

        // Toggle read/unread exclusively in /api/quotes
        assertThat(call(other.user(), HttpMethod.PATCH, QUOTES_API + "/" + quoteId + "/unread", Map.of("unread", false), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(owner.user(), HttpMethod.PATCH, QUOTES_API + "/" + quoteId + "/unread", Map.of("unread", false), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(owner.token(), HttpMethod.GET, QUOTES_API + "/unread-count", null).getBody().path("unreadCount").asLong())
                .isZero();
        assertThat(call(owner.user(), HttpMethod.PATCH, QUOTES_API + "/" + quoteId + "/unread", Map.of("unread", true), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        // Quote editing is forbidden (immutability)
        var quoteDetail = call(owner.token(), HttpMethod.GET, QUOTES_API + "/" + quoteId, null).getBody();
        assertThat(call(owner.token(), HttpMethod.PUT, LEGACY_IMPORTS + "/" + quoteId, quoteDetail.path("draft")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // Create editable order from quote (1:1) -> starts company sequence at 000001
        var createdOrderRes = call(owner.user(), HttpMethod.POST, QUOTES_API + "/" + quoteId + "/create-order", null, JsonNode.class);
        assertThat(createdOrderRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = createdOrderRes.getBody().path("id").asLong();
        assertThat(createdOrderRes.getBody().path("code").asText()).isEqualTo("000001");
        assertThat(createdOrderRes.getBody().path("unread").asBoolean()).isFalse();

        // Duplicate create-order is rejected with 409 Conflict
        assertThat(call(owner.user(), HttpMethod.POST, QUOTES_API + "/" + quoteId + "/create-order", null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        // Quote is now read and linked to generated order with sequential code 000001
        var quoteAfterOrder = call(owner.token(), HttpMethod.GET, QUOTES_API + "/" + quoteId, null).getBody();
        assertThat(quoteAfterOrder.path("unread").asBoolean()).isFalse();
        assertThat(quoteAfterOrder.path("orderId").asLong()).isEqualTo(orderId);
        assertThat(quoteAfterOrder.path("orderCode").asText()).isEqualTo("000001");

        // Manual order in the same company shares the exact same sequence -> 000002
        var manualOrder = call(owner.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", owner.customer(),
                "notes", "Pedido manual",
                "items", List.of(Map.of("productId", variant, "quantity", 2, "unitPrice", new BigDecimal("10.00"), "customDescription", "Manual"))
        ));
        assertThat(manualOrder.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(manualOrder.getBody().path("code").asText()).isEqualTo("000002");

        // Another company has its own independent sequence starting at 000001
        var otherOrder = call(other.token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", other.customer(),
                "notes", "Pedido outra empresa",
                "items", List.of(Map.of("productId", otherVariant, "quantity", 1, "unitPrice", new BigDecimal("8.00"), "customDescription", "Outro"))
        ));
        assertThat(otherOrder.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(otherOrder.getBody().path("code").asText()).isEqualTo("000001");

        // Editing the generated order NEVER modifies the original quote
        String originalDraftSnapshot = quoteDetail.path("draft").toString();
        var updatedOrder = call(owner.token(), HttpMethod.PUT, "/api/orders/" + orderId, Map.of(
                "customerId", owner.customer(),
                "notes", "Alteração comercial no pedido",
                "items", List.of(Map.of("productId", variant, "quantity", 99, "unitPrice", new BigDecimal("25.00"), "customDescription", "Editado"))
        ));
        assertThat(updatedOrder.getStatusCode()).isEqualTo(HttpStatus.OK);
        var quoteAfterEdit = call(owner.token(), HttpMethod.GET, QUOTES_API + "/" + quoteId, null).getBody();
        assertThat(quoteAfterEdit.path("draft").toString()).isEqualTo(originalDraftSnapshot);

        // PDF generation on order includes sequential number 000001
        var pdf = call(owner.user(), HttpMethod.GET, "/api/orders/" + orderId + "/pdf", null, byte[].class);
        assertThat(pdf.getStatusCode()).isEqualTo(HttpStatus.OK);
        var pdfReader = new com.lowagie.text.pdf.PdfReader(pdf.getBody());
        try {
            String pdfText = new com.lowagie.text.pdf.parser.PdfTextExtractor(pdfReader).getTextFromPage(1);
            assertThat(pdfText).contains("000001");
        } finally {
            pdfReader.close();
        }

        // Deleting generated order preserves original quote, re-enables create-order, and NEVER reuses 000001 -> gets 000003
        assertThat(call(owner.token(), HttpMethod.DELETE, "/api/orders/" + orderId, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        var quoteAfterDelete = call(owner.token(), HttpMethod.GET, QUOTES_API + "/" + quoteId, null).getBody();
        assertThat(quoteAfterDelete.path("orderId").isNull()).isTrue();
        assertThat(quoteAfterDelete.path("draft").toString()).isEqualTo(originalDraftSnapshot);
        var recreatedOrder = call(owner.user(), HttpMethod.POST, QUOTES_API + "/" + quoteId + "/create-order", null, JsonNode.class);
        assertThat(recreatedOrder.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(recreatedOrder.getBody().path("code").asText()).isEqualTo("000003");
    }

    private JsonNode message(String body, String html) {
        var message = json.createObjectNode().put("internalDate", "1700000000000");
        var payload = message.putObject("payload").put("mimeType", "multipart/alternative");
        var headers = payload.putArray("headers");
        headers.addObject().put("name", "Subject").put("value", "Novo orçamento da loja");
        headers.addObject().put("name", "From").put("value", "Loja Fictícia <" + SENDER + ">");
        var parts = payload.putArray("parts");
        parts.addObject().put("mimeType", "text/plain").putObject("body")
                .put("data", Base64.getUrlEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
        parts.addObject().put("mimeType", "text/html").putObject("body")
                .put("data", Base64.getUrlEncoder().encodeToString(html.getBytes(StandardCharsets.UTF_8)));
        return message;
    }
}
