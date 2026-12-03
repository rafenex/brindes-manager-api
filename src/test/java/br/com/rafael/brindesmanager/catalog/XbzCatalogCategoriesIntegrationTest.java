package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class XbzCatalogCategoriesIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void classifiesCommercialFamiliesConsistentlyAcrossReferences() throws Exception {
        var tenant = tenant();
        var mapper = new ObjectMapper();
        var rows = mapper.createArrayNode();
        var families = Map.of(
                "Blocos e Cadernetas", Map.of("12362", "Agenda diária 2027", "13287", "Agenda diária 2027",
                        "15111", "Agenda diária 2027", "15578", "Planner permanente emborrachado"),
                "Carregadores", Map.of("06073", "Carregador via indução", "18565", "Carregador rápido de indução"),
                "Linha Masculina", Map.of("19257", "Kit limpeza sapatos 5 peças", "19263", "Kit limpeza sapatos 5 peças"),
                "Pastas", Map.of("09374", "Pasta notebook 15,6", "13253", "Pasta plástica zip zap"));
        families.values().forEach(products -> products.forEach((reference, name) -> rows.addObject()
                .put("CodigoXbz", "TEST-" + reference).put("CodigoAmigavel", reference).put("Nome", name)));
        simulator.body = mapper.writeValueAsString(rows);
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        families.forEach((category, products) -> products.keySet().forEach(reference ->
                assertThat(item(tenant, reference).path("categoryName").asText()).as(reference).isEqualTo(category)));
    }

    @Test
    void usesCommercialMappingBeforeProviderLabelsAndLeavesUnclassifiedProductsAlone() {
        var tenant = tenant();
        simulator.body = """
                [
                  {"CodigoXbz":"X1","CodigoAmigavel":"02168","Nome":"Mochila Poliéster 21L"},
                  {"CodigoXbz":"X2","CodigoAmigavel":"02168","Nome":"Mochila Poliéster 21L","WebTipo":"Canecas"},
                  {"CodigoXbz":"X3","CodigoAmigavel":"02504","Nome":"Catálogo XBZ","WebTipo":"***FINAL DE ANO***"},
                  {"CodigoXbz":"X4","CodigoAmigavel":"NOVO","Nome":"Produto novo","WebTipo":"Canecas"},
                  {"CodigoXbz":"X5","CodigoAmigavel":"LIQUIDACAO","Nome":"Outro produto","WebTipo":"PONTA DE ESTOQUE"}
                ]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(item(tenant, "02168").path("categoryName").asText()).isEqualTo("Malas Mochilas Bolsas");
        assertThat(item(tenant, "02168").path("variants").size()).isEqualTo(2);
        assertThat(item(tenant, "02504").path("categoryId").isNull()).isTrue();
        assertThat(item(tenant, "NOVO").path("categoryName").asText()).isEqualTo("Canecas");
        assertThat(item(tenant, "LIQUIDACAO").path("categoryId").isNull()).isTrue();

        simulator.body = simulator.body.replace("\"WebTipo\":\"Canecas\"", "\"WebTipo\":\"***Verão***\"");
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(item(tenant, "NOVO").path("categoryId").isNull()).isTrue();
        assertThat(item(tenant, "02168").path("categoryName").asText()).isEqualTo("Malas Mochilas Bolsas");
    }

    @Test
    void importsAndReusesCategoriesByCompany() {
        var first = tenant();
        var second = tenant();
        long existing = createCategory(first, "Canecas");
        assertThat(call(first.user().token(), HttpMethod.DELETE, "/api/categories/" + existing, null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        simulator.body = """
                [
                  {"CodigoXbz":"X1","CodigoAmigavel":"CAN-1","Nome":"Caneca","WebTipo":" canecas "},
                  {"CodigoXbz":"X2","CodigoAmigavel":"CAN-2","Nome":"Caneca Inox","WebTipo":"CANECAS"},
                  {"CodigoXbz":"X3","CodigoAmigavel":"SEM-CAT","Nome":"Sem categoria","WebSubTipo":"Ignorado"}
                ]
                """;
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sync(first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(first.user().token(), HttpMethod.DELETE, "/api/categories/" + existing, null)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var categories = call(first.user().token(), HttpMethod.GET, "/api/categories", null).getBody();
        assertThat(categories.size()).isOne();
        assertThat(categories.get(0).path("id").asLong()).isEqualTo(existing);
        assertThat(categories.get(0).path("source").asText()).isEqualTo("MANUAL");
        assertThat(item(first, "CAN-2").path("categoryId").asLong()).isEqualTo(existing);
        assertThat(item(first, "SEM-CAT").path("categoryId").isNull()).isTrue();

        assertThat(sync(second).getStatusCode()).isEqualTo(HttpStatus.OK);
        var secondCategory = item(second, "CAN-1");
        assertThat(secondCategory.path("categoryName").asText()).isEqualTo("Canecas");
        assertThat(secondCategory.path("categoryId").asLong()).isNotEqualTo(existing);
        assertThat(call(second.user().token(), HttpMethod.GET, "/api/categories", null).getBody()
                .get(0).path("source").asText()).isEqualTo("XBZ");
    }

    @Test
    void editsOnlyCompanyCategoryAndPreservesBothAssignmentAndRemovalOnRepeatSync() {
        var tenant = tenant();
        var other = tenant();
        long chosen = createCategory(tenant, "Personalizada");
        long foreign = createCategory(other, "Outra empresa");
        simulator.body = """
                [
                  {"CodigoXbz":"X1","CodigoAmigavel":"CAN-1","Nome":"Caneca","WebTipo":"Canecas","PrecoVenda":10},
                  {"CodigoXbz":"X2","CodigoAmigavel":"CAN-1","Nome":"Caneca variante","WebTipo":"Canecas"}
                ]
                """;
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        var variants = item(tenant, "CAN-1").path("variants");
        String productPath = "/api/products/" + variants.get(0).path("id").asLong();
        String secondVariantPath = "/api/products/" + variants.get(1).path("id").asLong();
        String categoryPath = productPath + "/category";

        assertThat(call(other.user(), HttpMethod.GET, productPath, null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(other.user(), HttpMethod.PATCH, categoryPath, Map.of("categoryId", foreign), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(tenant.user(), HttpMethod.PATCH, categoryPath, Map.of("categoryId", foreign), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(tenant.user(), HttpMethod.PATCH, categoryPath, Map.of("name", "Alterado"), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(tenant.user(), HttpMethod.PUT, productPath,
                Map.of("reference", "MUDOU", "name", "Alterado", "basePrice", 99, "categoryId", chosen, "supplierId", tenant.supplier()),
                String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(sync(other).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(tenant.user(), HttpMethod.PATCH, categoryPath,
                Map.of("categoryId", chosen, "name", "Alterado"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        var edit = call(tenant.user().token(), HttpMethod.GET, productPath, null).getBody();
        assertThat(edit.path("source").asText()).isEqualTo("XBZ");
        assertThat(edit.path("name").asText()).isEqualTo("Caneca");
        assertThat(edit.path("basePrice").asInt()).isEqualTo(10);
        assertThat(call(tenant.user().token(), HttpMethod.GET, secondVariantPath, null).getBody()
                .path("categoryId").asLong()).isEqualTo(chosen);

        simulator.body = simulator.body.replace("Canecas", "Copos");
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(item(tenant, "CAN-1").path("categoryId").asLong()).isEqualTo(chosen);
        assertThat(item(other, "CAN-1").path("categoryName").asText()).isEqualTo("Canecas");
        assertThat(sync(other).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(item(other, "CAN-1").path("categoryName").asText()).isEqualTo("Copos");

        assertThat(call(tenant.user(), HttpMethod.PATCH, categoryPath,
                Collections.singletonMap("categoryId", null), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(sync(tenant).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(item(tenant, "CAN-1").path("categoryId").isNull()).isTrue();
        assertThat(item(other, "CAN-1").path("categoryName").asText()).isEqualTo("Copos");

        assertThat(call(asRegularUser(tenant.user()), HttpMethod.PATCH, categoryPath,
                Map.of("categoryId", chosen), String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long createCategory(Tenant tenant, String name) {
        var response = call(tenant.user().token(), HttpMethod.POST, "/api/categories", Map.of("name", name));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("id").asLong();
    }

    private JsonNode item(Tenant tenant, String reference) {
        return call(tenant.user().token(), HttpMethod.GET, "/api/catalog?q=" + reference, null)
                .getBody().path("items").get(0);
    }
}
