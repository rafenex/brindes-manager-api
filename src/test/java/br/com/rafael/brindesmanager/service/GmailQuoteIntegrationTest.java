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
    private static final String QUOTES = "/api/orders/imports";
    private static final String SENDER = "ordens@loja.example";
    private final List<Long> cleanup = new ArrayList<>();
    @Autowired ObjectMapper json;
    @Autowired GmailIntegrationService integration;
    @Autowired StoreQuoteService storeQuotes;
    @MockitoBean GmailClient gmail;

    @AfterEach
    void clearQuotes() {
        for (long company : cleanup) {
            jdbc.update("delete from store_quotes where company_id=?", company);
            jdbc.update("delete from gmail_settings where company_id=?", company);
            jdbc.update("delete from loja_publication_variants where company_id=?", company);
            jdbc.update("delete from loja_publications where company_id=?", company);
        }
    }

    @Test
    void authorizesRefreshesDeduplicatesAndCreatesOnlyBudgets() throws Exception {
        var owner = fixture();
        var other = fixture();
        cleanup.add(owner.company());
        long variant = createProduct(owner, "01234A-AZC", "Caneca", new BigDecimal("5.00"), "Canecas").path("id").asLong();
        long product = jdbc.queryForObject("select product_id from catalog_variants where id=?", Long.class, variant);
        jdbc.update("insert into loja_publications(company_id,product_id,external_id,status) values (?,?,91,'PUBLISHED')",
                owner.company(), product);
        jdbc.update("insert into loja_publication_variants(company_id,product_id,variant_id,external_id) values (?,?,?,91)",
                owner.company(), product, variant);
        jdbc.update("update customers set email=? where id=?", "cliente@example.test", owner.customer());

        assertThat(call(owner.token(), HttpMethod.PUT, SETTINGS, Map.of("clientId", "fake-client",
                "clientSecret", "fake-secret", "sender", SENDER, "automatic", true)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(other.token(), HttpMethod.GET, SETTINGS, null).getBody().path("configured").asBoolean()).isFalse();
        assertThat(call(asRegularUser(other.user()), HttpMethod.GET, SETTINGS, null, JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(jdbc.queryForObject("select client_secret from gmail_settings where company_id=?", String.class, owner.company()))
                .startsWith("v1.").doesNotContain("fake-secret");

        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        headers.set("X-Forwarded-Proto", "https");
        var start = http.exchange(SETTINGS + "/oauth/start", HttpMethod.POST, new HttpEntity<>(headers), JsonNode.class);
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(start.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("; Secure", "; HttpOnly");
        var query = UriComponentsBuilder.fromUriString(start.getBody().path("url").asText()).build().getQueryParams();
        assertThat(query.getFirst("redirect_uri"))
                .isEqualTo("https://manager.dvrbrindes.com.br" + SETTINGS + "/oauth/callback");
        assertThat(query.getFirst("scope")).isEqualTo(GmailIntegrationService.SCOPE);
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
        String state = query.getFirst("state");
        String cookie = start.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0].split("=", 2)[1];
        assertThat(integration.callback(state, "incorrect", "test-code")).isFalse();
        verifyNoInteractions(gmail);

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
        assertThat(callback.getHeaders().getLocation())
                .hasToString("https://manager.dvrbrindes.com.br/integrations?gmail=connected");
        assertThat(integration.callback(state, cookie, "test-code")).isFalse();

        when(gmail.token("fake-client", "fake-secret", "refresh_token", "refresh", null, null))
                .thenReturn(json.createObjectNode().put("access_token", "renewed").put("expires_in", 3600));
        var listing = json.createObjectNode();
        var messages = listing.putArray("messages");
        messages.addObject().put("id", "gmail-1");
        messages.addObject().put("id", "gmail-2");
        when(gmail.read(eq("renewed"), eq("messages"), contains(SENDER), isNull())).thenReturn(listing);
        String body = "Nome: Pessoa Fictícia\nOrçamento em texto livre";
        String html;
        try (var fixture = getClass().getResourceAsStream("/gmail/loja-integrada-orcamento.html")) {
            html = new String(fixture.readAllBytes(), StandardCharsets.UTF_8);
        }
        when(gmail.read("renewed", "messages/gmail-1", null, null)).thenReturn(message(body, html));
        when(gmail.read("renewed", "messages/gmail-2", null, null)).thenReturn(message(body, html.replace("01234A-AZC", "SEM-VINCULO")));
        integration.scheduled();
        verify(gmail, never()).read(eq("renewed"), eq("messages"), anyString(), isNull());
        assertThat(call(owner.token(), HttpMethod.POST, SETTINGS + "/sync", null).getBody().path("imported").asInt()).isEqualTo(2);
        assertThat(call(owner.token(), HttpMethod.POST, SETTINGS + "/sync", null).getBody().path("imported").asInt()).isZero();
        verify(gmail, times(1)).read("renewed", "messages/gmail-1", null, null);
        var orders = call(owner.token(), HttpMethod.GET, "/api/orders", null).getBody();
        assertThat(orders).hasSize(1);
        var order = orders.get(0);
        assertThat(order.path("origin").asText()).isEqualTo("LOJA_INTEGRADA");
        assertThat(order.path("status").asText()).isEqualTo("BUDGET");
        assertThat(order.path("unread").asBoolean()).isTrue();
        var details = call(owner.token(), HttpMethod.GET, "/api/orders/" + order.path("id").asLong(), null).getBody();
        assertThat(details.path("notes").isNull()).isTrue();
        assertThat(details.path("customerMessage").asText()).isEqualTo("Modelo sem personalização");
        long orderId = order.path("id").asLong();
        String unread = "/api/orders/" + orderId + "/unread";
        assertThat(call(other.user(), HttpMethod.PATCH, unread, Map.of("unread", false), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(owner.user(), HttpMethod.PATCH, unread, Map.of("unread", false), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        var read = call(owner.token(), HttpMethod.GET, "/api/orders/" + orderId, null).getBody();
        assertThat(read.path("unread").asBoolean()).isFalse();
        assertThat(read.path("status").asText()).isEqualTo("BUDGET");
        assertThat(call(owner.user(), HttpMethod.PATCH, unread, Map.of("unread", true), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(owner.token(), HttpMethod.GET, "/api/orders/" + orderId, null).getBody()
                .path("unread").asBoolean()).isTrue();
        verify(gmail, times(1)).read("renewed", "messages/gmail-1", null, null);
        jdbc.update("update store_quotes set draft=draft-'message',original=? where order_id=?",
                "CEP: 01001000\n\nMensagem sintética 5678\n\nPedido\nNome do produto", orderId);
        jdbc.update("update customer_orders set notes=?,updated_at=now() where id=?", "Nota interna preservada", orderId);
        storeQuotes.recoverLocalQuotes();
        var recovered = call(owner.token(), HttpMethod.GET, "/api/orders/" + orderId, null).getBody();
        assertThat(recovered.path("customerMessage").asText()).isEqualTo("Mensagem sintética 5678");
        assertThat(recovered.path("notes").asText()).isEqualTo("Nota interna preservada");
        var pdf = call(owner.user(), HttpMethod.GET, "/api/orders/" + orderId + "/pdf", null, byte[].class);
        assertThat(pdf.getStatusCode()).isEqualTo(HttpStatus.OK);
        var reader = new com.lowagie.text.pdf.PdfReader(pdf.getBody());
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertThat(text).contains("Nota interna preservada").doesNotContain("Mensagem sintética 5678");
        } finally {
            reader.close();
        }
        assertThat(order.path("customerId").asLong()).isEqualTo(owner.customer());
        assertThat(order.path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(order.path("items").get(0).path("customDescription").asText()).isEqualTo("Cor: Azul Claro");
        assertThat(jdbc.queryForObject("select sale_price from catalog_company_products where company_id=? and product_id=?",
                BigDecimal.class, owner.company(), product)).isEqualByComparingTo("5.00");

        var list = call(owner.token(), HttpMethod.GET, QUOTES, null).getBody();
        assertThat(list).hasSize(1);
        long quote = list.get(0).path("id").asLong();
        String route = QUOTES + "/" + quote;
        assertThat(call(other.token(), HttpMethod.GET, route, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var review = call(owner.token(), HttpMethod.GET, route, null).getBody();
        assertThat(review.path("pendingReason").asText()).contains("sem vínculo");
        assertThat(review.path("original").asText()).contains("Pessoa Fictícia").doesNotContain("<table>");
        var draft = (com.fasterxml.jackson.databind.node.ObjectNode) review.path("draft");
        ((com.fasterxml.jackson.databind.node.ObjectNode) draft.path("items").get(0)).put("variantId", variant);
        var resolved = call(owner.token(), HttpMethod.PUT, route, draft).getBody();
        assertThat(resolved.path("orderId").asLong()).isPositive();
        assertThat(jdbc.queryForObject("select count(*) from customer_orders where company_id=?", Long.class, owner.company()))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from customers where company_id=?", Long.class, owner.company()))
                .isEqualTo(1);

        when(gmail.read(eq("renewed"), eq("messages"), anyString(), isNull())).thenThrow(new GmailClient.Failure(true));
        assertThat(call(owner.token(), HttpMethod.POST, SETTINGS + "/sync", null).getBody()
                .path("authorizationFailed").asBoolean()).isTrue();
        assertThat(call(owner.token(), HttpMethod.DELETE, SETTINGS + "/connection", null).getBody().path("connected").asBoolean()).isFalse();
        assertThat(call(owner.token(), HttpMethod.GET, route, null).getBody().path("status").asText()).isEqualTo("CONVERTED");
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
