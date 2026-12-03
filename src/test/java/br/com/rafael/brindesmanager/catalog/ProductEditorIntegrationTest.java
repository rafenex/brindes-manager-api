package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductEditorIntegrationTest extends CatalogIntegrationSupport {
    private static final String EDITOR = "/api/products/editor";
    private static final String MAIN = "https://example.test/principal.png";
    private static final String SECOND = "https://example.test/secundaria.png";

    @Test
    void savesSimpleProductsAndOptionalVariationsWithGalleryAndOnePrice() {
        var owner = fixture();
        var foreign = fixture();
        var request = editorRequest("MAN-021", "Produto próprio");
        request.put("supplierId", manualSupplier(owner.token()));
        request.put("newCategoryName", "Categoria 021");
        request.put("sourcePrice", 30);
        request.put("simpleStock", 12);
        var created = call(owner.token(), HttpMethod.POST, EDITOR, request);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var simple = created.getBody();
        String path = EDITOR + "/" + simple.path("id").asLong();
        assertThat(simple.path("variants")).isEmpty();
        assertThat(simple.path("simpleVariant").path("stock").asLong()).isEqualTo(12);
        assertThat(simple.path("sourcePrice").decimalValue()).isEqualByComparingTo("30");
        assertThat(simple.path("markupPercent").decimalValue()).isEqualByComparingTo("50");
        assertThat(simple.path("imageUrls").get(0).asText()).isEqualTo(MAIN);
        assertThat(call(foreign.token(), HttpMethod.GET, path, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        request.remove("newCategoryName");
        request.put("revision", simple.path("revision").asText());
        request.put("categoryId", simple.path("categoryId").asLong());
        request.put("variants", List.of(Map.of("reference", "MAN-021-A", "color", "Azul", "size", "M",
                "stock", 3, "imageUrls", List.of(SECOND, MAIN)),
                Map.of("reference", "MAN-021-B", "color", "Branco", "stock", 8, "imageUrls", List.of())));
        request.put("imageUrls", List.of(SECOND));
        assertThat(call(owner.token(), HttpMethod.PUT, path, request).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(owner.token(), HttpMethod.PUT, path, request).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var item = item(owner.token(), "MAN-021");
        assertThat(item.path("imageUrls").get(0).asText()).isEqualTo(SECOND);
        assertThat(item.path("variants")).hasSize(2)
                .allSatisfy(variant -> assertThat(variant.path("salePrice").asInt()).isEqualTo(45));
        var blue = item.path("variants").get(0);
        assertThat(blue.path("reference").asText()).isEqualTo("MAN-021-A");
        assertThat(blue.path("stockQuantity").asInt()).isEqualTo(3);
        assertThat(blue.path("size").asText()).isEqualTo("M");
        assertThat(blue.path("imageUrl").asText()).isEqualTo(SECOND);
        request.put("revision", call(owner.token(), HttpMethod.GET, path, null).getBody().path("revision").asText());
        request.put("imageUrls", List.of("file:///etc/passwd"));
        assertThat(call(owner.token(), HttpMethod.PUT, path, request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(item(owner.token(), "MAN-021").path("imageUrls").get(0).asText()).isEqualTo(SECOND);
        request.put("sourcePrice", null);
        request.put("imageUrls", List.of(SECOND));
        var cleared = call(owner.token(), HttpMethod.PUT, path, request);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cleared.getBody().path("sourcePrice").isNull()).isTrue();
        assertThat(cleared.getBody().path("markupPercent").isNull()).isTrue();
        assertThat(cleared.getBody().path("salePrice").asInt()).isEqualTo(45);
    }

    @Test
    void keepsTenantImageAndVariantEditsAfterSupplierRefresh() {
        var owner = tenant();
        var other = tenant();
        simulator.body = """
                [
                  {"CodigoXbz":"E1","CodigoAmigavel":"EDITOR","CodigoComposto":"ED-A","Nome":"Copo","WebTipo":"Copos","Descricao":"Descrição do fornecedor",
                   "ImageLink":"https://example.test/origem.png","CorWebPrincipal":"Azul","PrecoVenda":20,"QuantidadeDisponivel":2},
                  {"CodigoXbz":"E2","CodigoAmigavel":"EDITOR","CodigoComposto":"ED-B","Nome":"Copo","WebTipo":"Copos",
                   "PrecoVenda":25,"QuantidadeDisponivel":8}
                ]
                """;
        assertThat(sync(owner).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sync(other).getStatusCode()).isEqualTo(HttpStatus.OK);
        var initial = item(owner.user().token(), "EDITOR");
        assertThat(initial.path("description").asText()).isEqualTo("Descrição do fornecedor");
        String path = EDITOR + "/" + initial.path("id").asLong();
        long first = initial.path("variants").get(0).path("id").asLong();
        long removed = initial.path("variants").get(1).path("id").asLong();
        var request = editorRequest("EDITOR", "Copo personalizado");
        request.put("description", "Descrição editada manualmente");
        request.put("sourcePrice", 1);
        request.put("revision", call(owner.user().token(), HttpMethod.GET, path, null).getBody().path("revision").asText());
        request.put("imageUrls", List.of());
        request.put("variants", List.of(Map.of("id", first, "reference", "EDITADO", "color", "Verde",
                "size", "Único", "stock", 99, "imageUrls", List.of(), "commercialName", "Verde floresta")));
        assertThat(call(owner.user().token(), HttpMethod.PUT, path, request).getStatusCode()).isEqualTo(HttpStatus.OK);

        simulator.body = simulator.body.replace("20,\"QuantidadeDisponivel\":2", "36,\"QuantidadeDisponivel\":13")
                .replace("Descrição do fornecedor", "Descrição nova do fornecedor")
                .replace("origem.png", "nova.png");
        assertThat(sync(owner).getStatusCode()).isEqualTo(HttpStatus.OK);
        var edited = item(owner.user().token(), "EDITOR");
        assertThat(edited.path("categoryId").isNull()).isTrue();
        assertThat(edited.path("imageUrls")).isEmpty();
        assertThat(edited.path("name").asText()).isEqualTo("Copo personalizado");
        assertThat(edited.path("description").asText()).isEqualTo("Descrição editada manualmente");
        assertThat(edited.path("variants")).hasSize(1);
        JsonNode variant = edited.path("variants").get(0);
        assertThat(variant.path("reference").asText()).isEqualTo("EDITADO");
        assertThat(variant.path("primaryColor").asText()).isEqualTo("Verde");
        assertThat(variant.path("size").asText()).isEqualTo("Único");
        assertThat(variant.path("imageUrl").isNull()).isTrue();
        assertThat(variant.path("stockQuantity").asInt()).isEqualTo(13);
        assertThat(variant.path("commercialName").asText()).isEqualTo("Verde floresta");
        assertThat(variant.path("sourcePrice").asInt()).isEqualTo(36);
        assertThat(variant.path("salePrice").asInt()).isEqualTo(45);
        var editor = call(owner.user().token(), HttpMethod.GET, path, null).getBody();
        assertThat(editor.path("description").asText()).isEqualTo("Descrição editada manualmente");
        assertThat(editor.path("sourcePrice").asInt()).isEqualTo(36);
        assertThat(editor.path("markupPercent").decimalValue()).isEqualByComparingTo("25");
        assertThat(item(owner.user().token(), "EDITOR&orderSelection=true").path("variants")).hasSize(1);
        assertThat(jdbc.queryForObject("select hidden from catalog_company_variants where company_id = ? and variant_id = ?",
                Boolean.class, owner.company(), removed)).isTrue();
        var untouched = item(other.user().token(), "EDITOR");
        assertThat(untouched.path("variants")).hasSize(2);
        assertThat(untouched.path("categoryName").asText()).isEqualTo("Copos");
        assertThat(untouched.path("variants").get(0).path("sourcePrice").asInt()).isEqualTo(20);
    }

    private Map<String, Object> editorRequest(String reference, String name) {
        var body = new LinkedHashMap<String, Object>();
        body.put("reference", reference);
        body.put("name", name);
        body.put("salePrice", 45);
        body.put("imageUrls", List.of(MAIN, SECOND));
        body.put("variants", List.of());
        return body;
    }

    private JsonNode item(String token, String reference) {
        var result = call(token, HttpMethod.GET, "/api/catalog?q=" + reference, null);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        return result.getBody().path("items").get(0);
    }
}
