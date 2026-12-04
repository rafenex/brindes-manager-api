package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class GmailQuoteParserTest {
    @Test
    void readsTheSanitizedStoreNotificationEvenWhenThereIsAPlainAlternative() throws Exception {
        String html;
        try (var fixture = getClass().getResourceAsStream("/gmail/loja-integrada-orcamento.html")) {
            html = new String(fixture.readAllBytes(), StandardCharsets.UTF_8);
        }
        String plain = "Nome: Pessoa Fictícia\nSolicitação em texto livre";
        var message = new ObjectMapper().createObjectNode();
        var parts = message.putObject("payload").putArray("parts");
        for (var entry : java.util.Map.of("text/plain", plain, "text/html", html).entrySet()) {
            parts.addObject().put("mimeType", entry.getKey()).putObject("body")
                    .put("data", Base64.getUrlEncoder().encodeToString(entry.getValue().getBytes(StandardCharsets.UTF_8)));
        }
        var content = GmailQuoteParser.content(message);
        var draft = GmailQuoteParser.parse(content);
        assertThat(content.original()).isEqualTo(plain);
        assertThat(draft.name()).isEqualTo("Pessoa Fictícia");
        assertThat(draft.email()).isEqualTo("cliente@example.test");
        assertThat(draft.document()).isEqualTo("000.000.000-00");
        assertThat(draft.phone()).isEqualTo("(11) 90000-0000");
        assertThat(draft.postalCode()).isEqualTo("01001-000");
        assertThat(draft.message()).isEqualTo("Modelo sem personalização");
        assertThat(draft.total()).isEqualByComparingTo("1250.00");
        assertThat(draft.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("Caneca de teste");
            assertThat(item.sku()).isEqualTo("01234A-AZC");
            assertThat(item.variation()).isEqualTo("Cor: Azul Claro");
            assertThat(item.quantity()).isEqualTo(100);
            assertThat(item.unitPrice()).isEqualByComparingTo("12.50");
            assertThat(item.total()).isEqualByComparingTo("1250.00");
        });
    }

    @Test
    void recoversAnUnlabeledMessageBetweenPostalCodeAndOrderHeading() {
        String original = "CEP: 01001000\n\n Mensagem sintética 5678\n\n Pedido\nNome do produto";
        assertThat(GmailQuoteParser.parseStored(original).message()).isEqualTo("Mensagem sintética 5678");
        assertThat(GmailQuoteParser.parseStored(original.replace("Mensagem sintética 5678", "")).message()).isNull();
    }

    @Test
    void readsHtmlTablesWithoutInterpretingMarkup() {
        String html = """
                <p>Nome: Pessoa Fictícia</p><p>E-mail: contato@example.test</p>
                <table><tr><th>Produto</th><th>SKU</th><th>Quantidade</th><th>Preço unitário</th><th>Subtotal</th></tr>
                <tr><td>Caneca &amp; Caixa</td><td>AZ-1</td><td>4</td><td>R$ 1.500,20</td><td>R$ 6.000,80</td></tr></table>
                <script>ignorado()</script>
                """;
        var message = new ObjectMapper().createObjectNode();
        var part = message.putObject("payload").putArray("parts").addObject().put("mimeType", "text/html");
        part.putObject("body").put("data", Base64.getUrlEncoder().encodeToString(html.getBytes(StandardCharsets.UTF_8)));
        var content = GmailQuoteParser.content(message);
        var draft = GmailQuoteParser.parse(content.text());
        assertThat(content.original()).isEqualTo(html);
        assertThat(content.text()).doesNotContain("ignorado");
        assertThat(draft.name()).isEqualTo("Pessoa Fictícia");
        assertThat(draft.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("Caneca & Caixa");
            assertThat(item.sku()).isEqualTo("AZ-1");
            assertThat(item.quantity()).isEqualTo(4);
            assertThat(item.unitPrice()).isEqualByComparingTo("1500.20");
            assertThat(item.total()).isEqualByComparingTo("6000.80");
        });
    }
}
