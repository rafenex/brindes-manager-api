package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogQueryIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void paginatesGroupsSearchesAndFiltersWithoutAnyProviderCall() {
        var tenant = tenant();
        String token = tenant.user().token();

        assertThat(call(null, HttpMethod.GET, "/api/catalog", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        var empty = call(token, HttpMethod.GET, "/api/catalog", null);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(empty.getHeaders().getCacheControl()).contains("no-store");
        assertThat(empty.getBody().path("totalItems").asLong()).isZero();
        assertThat(empty.getBody().path("lastSync").isNull()).isTrue();

        createProduct(token, "MAN-1", "Caneca manual", new BigDecimal("25.50"), "Manuais");
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=MANUAL", null).getBody()
                .path("items").get(0).path("source").asText()).isEqualTo("MANUAL");
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=XBZ", null).getBody()
                .path("items").size()).isZero();

        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);

        var first = call(token, HttpMethod.GET, "/api/catalog?size=1&page=0", null).getBody();
        assertThat(first.path("totalItems").asLong()).isEqualTo(3);
        assertThat(first.path("size").asInt()).isEqualTo(1);
        assertThat(first.path("items").size()).isEqualTo(1);
        assertThat(first.path("items").get(0).path("reference").asText()).isEqualTo("BOLSA");

        var last = call(token, HttpMethod.GET, "/api/catalog?size=1&page=2", null).getBody();
        assertThat(last.path("items").get(0).path("reference").asText()).isEqualTo("MAN-1");

        var beyond = call(token, HttpMethod.GET, "/api/catalog?size=1&page=9", null).getBody();
        assertThat(beyond.path("items").size()).isZero();
        assertThat(beyond.path("totalItems").asLong()).isEqualTo(3);

        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=manual", null).getBody()
                .path("items").size()).isEqualTo(1);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=caNeCa", null).getBody()
                .path("items").size()).isEqualTo(2);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?q=001", null).getBody().path("items").get(0)
                .path("variants").toString()).contains("\"externalCode\":\"001\"");

        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=xbz", null).getBody()
                .path("totalItems").asLong()).isEqualTo(2);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=manual&q=CANECA", null).getBody()
                .path("totalItems").asLong()).isEqualTo(1);

        var sync = call(token, HttpMethod.GET, "/api/catalog", null).getBody().path("lastSync");
        assertThat(sync.path("productCount").asInt()).isEqualTo(2);
        assertThat(sync.path("completedAt").isNull()).isFalse();

        assertThat(call(token, HttpMethod.GET, "/api/catalog?size=101", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?page=-1", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?source=OUTRA", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(token, HttpMethod.GET, "/api/catalog?page=abc", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
