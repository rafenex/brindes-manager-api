package br.com.rafael.brindesmanager;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogQueryContractTest extends XbzCatalogTestFixtures {
    @Test
    void queryUsesOnlyTenantSnapshotAndPaginatesGroupsWhileProviderIsUnavailable() {
        var first = tenant();
        var second = tenant();
        assertThat(call(null, HttpMethod.GET, CATALOG, null, String.class).getStatusCode().value()).isEqualTo(401);
        assertThat(query(first, "").getBody()).contains("\"items\":[]", "\"lastSync\":null");
        assertThat(query(first, "?size=101").getStatusCode().value()).isEqualTo(400);
        assertThat(sync(first).getStatusCode().value()).isEqualTo(200);
        simulator.body = """
                [{"CodigoXbz":"001","CodigoAmigavel":"CANECA","Nome":"Caneca","QuantidadeDisponivel":32,"PrecoVenda":98.76}]
                """;
        assertThat(sync(second).getStatusCode().value()).isEqualTo(200);
        simulator.status = 500;
        int calls = simulator.calls.get();
        assertThat(query(first, "?size=1&page=0").getBody()).contains("BOLSA", "\"totalItems\":2").doesNotContain("CANECA");
        assertThat(query(first, "?size=1&page=1").getBody()).contains("CANECA").doesNotContain("BOLSA");
        assertThat(query(first, "?q=branca").getBody()).contains("\"codigoXbz\":\"001\"", "\"codigoXbz\":\"002\"");
        assertThat(query(first, "?q=caNe").getBody()).contains("\"codigoAmigavel\":\"CANECA\"");
        assertThat(query(first, "?q=001").getBody()).contains("\"stockQuantity\":0", "\"available\":false", "\"sourcePrice\":12.34");
        assertThat(query(second, "?q=001").getBody()).contains("\"stockQuantity\":32", "\"available\":true", "\"sourcePrice\":98.76")
                .doesNotContain("\"codigoXbz\":\"002\"");
        assertThat(query(second, "?q=002").getBody()).contains("\"items\":[]");
        assertThat(query(first, "?q=003").getBody()).contains("\"stockQuantity\":null", "\"available\":null");
        jdbc.update("update xbz_company_variant set confirmation_status = 'UNCONFIRMED', stock_reported_in_latest = false where company_id = ? and codigo_xbz = '002'", first.company());
        assertThat(query(first, "?q=002").getBody()).contains("UNCONFIRMED", "\"stockQuantity\":null", "\"unconfirmedVariantCount\":1");
        jdbc.update("update xbz_company_variant set confirmation_status = 'CONFIRMED_ABSENT' where company_id = ? and codigo_xbz = '002'", first.company());
        assertThat(query(first, "?q=002").getBody()).contains("CONFIRMED_ABSENT", "\"stockQuantity\":0");
        assertThat(simulator.calls.get()).isEqualTo(calls);
    }
}
