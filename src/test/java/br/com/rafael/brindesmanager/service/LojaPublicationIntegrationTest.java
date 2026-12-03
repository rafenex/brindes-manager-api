package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

class LojaPublicationIntegrationTest extends CatalogIntegrationSupport {
    private static final String SETTINGS = "/api/integrations/loja-integrada";
    private static final String IMAGE = "https://example.test/catalog-image.png";

    @MockitoBean private LojaIntegradaClient client;
    @Autowired private ObjectMapper json;
    private final List<Long> settingsCompanies = new ArrayList<>();
    private Store store;

    @BeforeEach
    void simulateStore() {
        store = new Store();
        when(client.publicationRequest(anyString(), anyString(), anyString(), nullable(JsonNode.class), anyString()))
                .thenAnswer(call -> store.exchange(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        call.getArgument(3)));
    }

    @AfterEach
    void clearSettings() {
        settingsCompanies.forEach(company -> jdbc.update("delete from loja_integrada_settings where company_id = ?", company));
    }

    @Test
    void rejectsUnpricedInactiveCategoriesAndForeignRequestsBeforeContactingStore() {
        var owner = fixture();
        var other = fixture();
        long id = simple(owner);
        assertThat(publish(other, id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(asRegularUser(other.user()), HttpMethod.POST, route(id, "publicar"), null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(act(owner, id, "retirar").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        configure(owner, "test-token-owner");
        jdbc.update("update catalog_company_products set sale_price = null where company_id = ? and product_id = ?", owner.company(), id);
        assertThat(item(owner).path("publicationBlockReason").asText()).contains("preço de venda");
        var unpriced = publish(owner, id);
        assertThat(unpriced.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unpriced.getBody().toString()).contains("preço de venda");
        jdbc.update("update catalog_company_products set sale_price = 12 where company_id = ? and product_id = ?", owner.company(), id);
        jdbc.update("update categories set active = false where company_id = ?", owner.company());
        assertThat(item(owner).path("publicationBlockReason").asText()).contains("categoria ativa");
        assertThat(publish(owner, id).getBody().toString()).contains("categoria ativa");
        assertThat(store.tokens).isEmpty();
    }

    @Test
    void publishesSimpleProductWithdrawsAndRepublishesTheSameId() {
        var owner = fixture();
        configure(owner, "test-token-owner");
        long id = simple(owner);
        var original = item(owner);
        assertThat(original.path("publicationStatus").asText()).isEqualTo("NOT_PUBLISHED");

        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).hasSize(1);
        long external = store.products.keySet().iterator().next();
        assertThat(store.products.get(external).path("tipo").asText()).isEqualTo("normal");
        assertThat(store.prices.get(external)).isEqualByComparingTo("12.50");
        assertThat(store.stock).isEmpty();
        assertThat(item(owner).path("publicationStatus").asText()).isEqualTo("PUBLISHED");

        assertThat(act(owner, id, "retirar").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products.get(external).path("ativo").asBoolean()).isFalse();
        assertThat(item(owner).path("publicationStatus").asText()).isEqualTo("WITHDRAWN");
        assertThat(item(owner).path("variants")).isEqualTo(original.path("variants"));

        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).containsOnlyKeys(external);
        assertThat(store.products.get(external).path("ativo").asBoolean()).isTrue();
        assertThat(store.tokens).containsOnly("test-token-owner");
    }

    @Test
    void recoversLostCategoryParentChildAndImageResponsesWithoutDuplicating() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long id = grouped(owner);
        for (String lost : List.of("category", "parent", "image", "child", "association")) {
            store.cutAfter = lost;
            var failure = publish(owner, id);
            assertThat(failure.getStatusCode()).as(lost).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(item(owner).path("publicationStatus").asText()).isEqualTo("FAILED");
        }

        var done = publish(owner, id);
        assertThat(done.getStatusCode()).as(() -> done.getBody().toString()).isEqualTo(HttpStatus.OK);
        assertThat(store.categories).hasSize(1);
        assertThat(store.productCreations).anySatisfy(parent -> {
            assertThat(parent.path("tipo").asText()).isEqualTo("atributo");
            assertThat(parent.path("grades").get(0).asText())
                    .isEqualTo("/api/v1/grades/" + store.grades.keySet().iterator().next());
            assertThat(parent.path("categorias").get(0).asText())
                    .isEqualTo("/api/v1/categoria/" + store.categories.keySet().iterator().next() + "/");
        });
        assertThat(store.products.values()).extracting(node -> node.path("sku").asText())
                .containsExactlyInAnyOrder("GROUP", "GROUP-A", "GROUP-B");
        assertThat(store.products.values().stream().filter(node -> node.path("tipo").asText().equals("atributo_opcao")))
                .allSatisfy(node -> assertThat(node.path("variacoes")).hasSize(1));
        assertThat(store.images).hasSize(1);
        assertThat(store.imageAssociations).hasSize(1);
        assertThat(store.associationWrites).isEqualTo(1);
        assertThat(store.prices.values()).allSatisfy(value -> assertThat(value).isEqualByComparingTo("24.50"));
        assertThat(store.prices).hasSize(2);
        assertThat(store.stock.values()).containsExactly(3L);
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).hasSize(3);
        assertThat(store.images).hasSize(1);
        assertThat(store.associationWrites).isEqualTo(1);
        assertThat(store.categories).hasSize(1);
    }

    @Test
    void usesColorsForNewProductsAndPreservesExistingGradeAssociationsOnRepublication() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long localId = grouped(owner);
        jdbc.update("""
                update catalog_variants v set secondary_color = 'AMARELO'
                from catalog_company_variants cv
                where cv.variant_id = v.id and v.product_id = ? and cv.company_id = ? and cv.display_reference = 'GROUP-B'
                """, localId, owner.company());
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.OK);
        var parent = store.products.values().stream()
                .filter(row -> row.path("tipo").asText().equals("atributo")).findFirst().orElseThrow();
        var color = store.grades.values().iterator().next();
        assertThat(color.path("nome_visivel").asText()).isEqualTo("Cor");
        assertThat(color.path("variacoes")).extracting(option -> option.path("nome").asText())
                .containsExactly("Azul", "Branco/Amarelo");
        assertThat(parent.path("descricao_completa").asText())
                .contains("Descrição", "Preço unitário estimado", "personalização e frete", "disponibilidade");

        var legacyGrade = store.grades.computeIfAbsent(500L, id -> json.createObjectNode().put("id", id)
                .put("nome", "Brindes Manager - Variação"));
        legacyGrade.putArray("variacoes").addObject().put("id", 501).put("nome", "Azul (GROUP-A)");
        parent.putArray("grades").add("/api/v1/grades/500");
        store.products.values().stream().filter(row -> row.path("tipo").asText().equals("atributo_opcao"))
                .forEach(row -> row.putArray("variacoes").add("/api/v1/grade/500/variacao/501"));
        jdbc.update("update catalog_products set description = 'Texto <editado>' where id = ?", localId);
        var ids = List.copyOf(store.products.keySet());
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).containsOnlyKeys(ids.toArray(Long[]::new));
        assertThat(store.productCreations).hasSize(3);
        assertThat(store.products.get(parent.path("id").asLong()).path("grades")).extracting(JsonNode::asText)
                .containsExactly("/api/v1/grades/500");
        assertThat(store.products.get(parent.path("id").asLong()).path("descricao_completa").asText())
                .contains("Texto &lt;editado&gt;");
        assertThat(store.products.values().stream().filter(row -> row.path("tipo").asText().equals("atributo_opcao")))
                .allSatisfy(row -> {
                    assertThat(row.path("variacoes").get(0).asText()).isEqualTo("/api/v1/grade/500/variacao/501");
                    assertThat(row.path("descricao_completa").asText()).contains("Texto &lt;editado&gt;");
                });
        assertThat(store.categories.values()).extracting(row -> row.path("nome").asText()).containsExactly("Canecas");
    }

    @Test
    void resumesWithTheLinkedParentAndSendsDocumentedChildUris() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long localId = grouped(owner, "03011C", "03011C-BCO/AMA", "03011C ÁZU_日本");
        long parentId = 405598501L;
        long existingImageId = 255818035L;
        long existingAssetId = 269452028L;
        long legacyGradeId = 5207986L;
        var legacyGrade = json.createObjectNode().put("id", legacyGradeId).put("nome", "Brindes Manager - Variação");
        legacyGrade.putArray("variacoes");
        store.grades.put(legacyGradeId, legacyGrade);
        store.products.put(parentId, json.createObjectNode()
                .put("id", parentId).put("sku", "03011C").put("tipo", "atributo").put("ativo", false));
        store.products.get(parentId).putArray("grades").add("/api/v1/grades/" + legacyGradeId);
        store.images.put(existingImageId, json.createObjectNode().put("id", existingImageId)
                .put("imagem_id", existingAssetId)
                .put("produto", "/api/v1/produto/" + parentId).put("posicao", 0));
        jdbc.update("""
                insert into loja_publications (company_id, product_id, external_id, status)
                values (?, ?, ?, 'FAILED')
                """, owner.company(), localId, parentId);
        jdbc.update("""
                insert into loja_publication_images (company_id, product_id, remote_product_id, url, position, external_id)
                values (?, ?, ?, ?, 0, ?)
                """, owner.company(), localId, parentId, IMAGE, existingImageId);
        jdbc.update("""
                update catalog_company_variants set image_urls = cast(? as jsonb)
                where company_id = ? and display_reference = ?
                """, "[\"https://example.test/extra.png\"]", owner.company(), "03011C ÁZU_日本");

        store.cutAfter = "child";
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(jdbc.queryForObject("""
                select pending_sku from loja_publication_variants where company_id = ? and product_id = ?
                """, String.class, owner.company(), localId)).isEqualTo("03011C-BCO-AMA");
        var result = publish(owner, localId);
        assertThat(result.getStatusCode()).as(() -> result.getBody().toString()).isEqualTo(HttpStatus.OK);
        long gradeId = store.grades.keySet().iterator().next();
        assertThat(store.productCreations).hasSize(2).allSatisfy(child -> {
            assertThat(child.path("tipo").asText()).isEqualTo("atributo_opcao");
            assertThat(child.path("pai").asText()).isEqualTo("/api/v1/produto/" + parentId);
            assertThat(child.path("variacoes")).hasSize(1);
            assertThat(child.path("variacoes").get(0).asText())
                    .matches("/api/v1/grade/" + gradeId + "/variacao/[0-9]+");
        });
        assertThat(store.productCreations).extracting(child -> child.path("sku").asText())
                .containsExactly("03011C-BCO-AMA", "03011C-AZU_-");
        assertThat(store.images).hasSize(2).containsKey(existingImageId);
        assertThat(store.images.values()).allSatisfy(image ->
                assertThat(image.path("produto").asText()).isEqualTo("/api/v1/produto/" + parentId));
        assertThat(store.imageAssociations).hasSize(2).anySatisfy((path, payload) -> {
            assertThat(path).startsWith("/v1/produto_imagem/" + parentId + "/grade_variacao/");
            assertThat(payload.path("imagens_ids").get(0).asLong()).isEqualTo(existingAssetId);
        });
        assertThat(item(owner).path("variants")).extracting(node -> node.path("reference").asText())
                .containsExactly("03011C-BCO/AMA", "03011C ÁZU_日本");
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.productCreations).hasSize(2);
        assertThat(store.products.get(parentId).path("grades").get(0).asText())
                .isEqualTo("/api/v1/grades/" + gradeId);
        assertThat(jdbc.queryForObject("""
                select external_id from loja_publications where company_id = ? and product_id = ?
                """, Long.class, owner.company(), localId)).isEqualTo(parentId);
    }

    @Test
    void rejectsNormalizedCollisionsBeforeWritingToTheStore() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long localId = grouped(owner, "GROUP/A", "group-a");
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(item(owner).path("publicationBlockReason").asText()).contains("mesmo SKU");
        assertThat(store.tokens).isEmpty();
    }

    @Test
    void checksEveryNormalizedSkuInTheStoreBeforeWriting() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long localId = grouped(owner, "GROUP/A", "GROUP/B");
        store.products.put(99L, json.createObjectNode().put("id", 99).put("sku", "GROUP-B").put("tipo", "normal"));

        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(store.products).containsOnlyKeys(99L);
        assertThat(store.productCreations).isEmpty();
        assertThat(store.grades).isEmpty();
        assertThat(store.categories).isEmpty();
    }

    @Test
    void normalizesTheParentSkuWithoutChangingItsCatalogReference() {
        var owner = fixture();
        configure(owner, "test-token-grouped");
        long localId = grouped(owner, "PÁI/1", "FILHO_A", "FILHO_B");
        assertThat(publish(owner, localId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.productCreations).extracting(payload -> payload.path("sku").asText())
                .containsExactly("PAI-1", "FILHO_A", "FILHO_B");
        assertThat(item(owner).path("reference").asText()).isEqualTo("PÁI/1");
    }

    @Test
    void continuesAfterTheLastCompletedVariation() {
        var owner = fixture();
        configure(owner, "test-token-resume");
        long id = grouped(owner);
        store.cutAfter = "GROUP-B";
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(store.prices).hasSize(1);
        long completed = store.prices.keySet().iterator().next();

        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.priceWrites).containsEntry(completed, 1);
        assertThat(store.prices).hasSize(2);

        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.priceWrites).containsEntry(completed, 2);
    }

    @Test
    void rejectsConcurrentPublicationAndStopsAtTheRemoteLimit() throws Exception {
        var owner = fixture();
        configure(owner, "test-token-concurrent");
        long id = simple(owner);
        store.blockCategoryRead = new CountDownLatch(1);
        store.continueCategoryRead = new CountDownLatch(1);
        var first = CompletableFuture.supplyAsync(() -> publish(owner, id));
        try {
            assertThat(store.blockCategoryRead.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            store.continueCategoryRead.countDown();
        }
        assertThat(first.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).hasSize(1);

        store.rateLimited = true;
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(item(owner).path("publicationStatus").asText()).isEqualTo("FAILED");
        assertThat(store.products).hasSize(1);
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).hasSize(1);
    }

    @Test
    void reusesImportedIdentifierAndRejectsUnownedSku() {
        var owner = fixture();
        configure(owner, "test-token-imported");
        long id = simple(owner);
        store.products.put(99L, json.createObjectNode().put("id", 99).put("sku", "SIMPLE").put("tipo", "normal")
                .put("ativo", true).put("marca", "/api/v1/marca/8"));
        var conflict = publish(owner, id);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(store.prices).isEmpty();
        jdbc.update("update catalog_products set source = 'LOJA_INTEGRADA', loja_integrada_id = 99 where id = ?", id);
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products).containsOnlyKeys(99L);
        assertThat(store.products.get(99L).path("marca").asText()).isEqualTo("/api/v1/marca/8");
    }

    private void configure(Fixture owner, String token) {
        settingsCompanies.add(owner.company());
        assertThat(call(owner.token(), HttpMethod.PUT, SETTINGS, Map.of("token", token)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private long simple(Fixture owner) {
        long variant = createProduct(owner, "SIMPLE", "Produto", new BigDecimal("12.50"), "Canecas").path("id").asLong();
        return jdbc.queryForObject("select product_id from catalog_variants where id = ?", Long.class, variant);
    }

    private long grouped(Fixture owner) {
        return grouped(owner, "GROUP-A", "GROUP-B");
    }

    private long grouped(Fixture owner, String firstReference, String secondReference) {
        return grouped(owner, "GROUP", firstReference, secondReference);
    }

    private long grouped(Fixture owner, String reference, String firstReference, String secondReference) {
        long supplier = manualSupplier(owner.token());
        var response = call(owner.token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", reference, "name", "Produto com variações", "description", "Descrição",
                "supplierId", supplier, "newCategoryName", "Canecas", "salePrice", 24.50,
                "imageUrls", List.of(IMAGE),
                "variants", List.of(Map.of("reference", firstReference, "color", "Azul", "stock", 3, "imageUrls", List.of(IMAGE)),
                        Map.of("reference", secondReference, "color", "Branco", "imageUrls", List.of()))));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("id").asLong();
    }

    private org.springframework.http.ResponseEntity<JsonNode> publish(Fixture owner, long id) {
        return act(owner, id, "publicar");
    }

    private org.springframework.http.ResponseEntity<JsonNode> act(Fixture owner, long id, String action) {
        return call(owner.token(), HttpMethod.POST, route(id, action), null);
    }

    private static String route(long id, String action) {
        return "/api/catalog/" + id + "/loja-integrada/" + action;
    }

    private JsonNode item(Fixture owner) {
        return call(owner.token(), HttpMethod.GET, "/api/catalog", null).getBody().path("items").get(0);
    }

    private final class Store {
        private final Map<Long, ObjectNode> products = new LinkedHashMap<>();
        private final Map<Long, ObjectNode> categories = new LinkedHashMap<>();
        private final Map<Long, ObjectNode> grades = new LinkedHashMap<>();
        private final Map<Long, ObjectNode> images = new LinkedHashMap<>();
        private final Map<String, ObjectNode> imageAssociations = new LinkedHashMap<>();
        private int associationWrites;
        private final Map<Long, BigDecimal> prices = new LinkedHashMap<>();
        private final Map<Long, Integer> priceWrites = new LinkedHashMap<>();
        private final Map<Long, Long> stock = new LinkedHashMap<>();
        private final List<ObjectNode> productCreations = new ArrayList<>();
        private final List<String> tokens = new ArrayList<>();
        private long nextId = 100;
        private String cutAfter;
        private volatile CountDownLatch blockCategoryRead;
        private volatile CountDownLatch continueCategoryRead;
        private boolean rateLimited;

        JsonNode exchange(String token, String method, String request, JsonNode payload) {
            tokens.add(token);
            if (rateLimited) {
                rateLimited = false;
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Limite simulado atingido.");
            }
            var uri = URI.create(request);
            String path = uri.getPath();
            return switch (method) {
                case "GET" -> get(path, uri.getRawQuery());
                case "POST" -> create(path, (ObjectNode) payload);
                case "PUT" -> update(path, (ObjectNode) payload);
                default -> throw new AssertionError(method + " " + path);
            };
        }

        private JsonNode get(String path, String query) {
            if (path.equals("/v1/categoria")) {
                if (blockCategoryRead != null) {
                    blockCategoryRead.countDown();
                    try {
                        if (!continueCategoryRead.await(5, TimeUnit.SECONDS)) throw new AssertionError("category read timed out");
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(exception);
                    }
                    blockCategoryRead = null;
                }
                return listing(categories.values());
            }
            if (path.equals("/v1/grades")) return listing(grades.values());
            if (path.equals("/v1/produto")) {
                String sku = URLDecoder.decode(query.split("&")[0].substring(4), StandardCharsets.UTF_8);
                return listing(products.values().stream().filter(product -> sku.equalsIgnoreCase(product.path("sku").asText())).toList());
            }
            if (path.equals("/v1/produto_imagem")) {
                var id = Long.parseLong(query.split("&")[0].substring(8));
                return listing(images.values().stream().filter(image -> Objects.equals(id,
                        LojaIntegradaPublicationStore.resourceId(image.path("produto").asText()))).toList());
            }
            if (path.contains("/grade_variacao/")) {
                requireImageAssociationParent(path);
                return imageAssociations.getOrDefault(path,
                        json.createObjectNode().set("imagens_ids", json.createArrayNode()));
            }
            long id = LojaIntegradaPublicationStore.resourceId(path);
            return switch (path.substring(0, path.lastIndexOf('/'))) {
                case "/v1/produto" -> products.get(id).deepCopy();
                case "/v1/grades" -> grades.get(id).deepCopy();
                case "/v1/produto_imagem" -> images.get(id).deepCopy();
                default -> throw new AssertionError(path);
            };
        }

        private JsonNode create(String path, ObjectNode payload) {
            var row = payload.deepCopy().put("id", nextId++);
            long id = row.path("id").asLong();
            if (path.equals("/v1/categoria")) {
                categories.put(id, row);
                lost("category");
            } else if (path.equals("/v1/grades")) {
                row.putArray("variacoes");
                grades.put(id, row);
            } else if (path.startsWith("/v1/grade/")) {
                long grade = Long.parseLong(path.split("/")[3]);
                grades.get(grade).withArray("variacoes").add(row);
            } else if (path.equals("/v1/produto")) {
                productCreations.add(payload.deepCopy());
                row.put("apelido", "slug-" + id);
                products.put(id, row);
                lost(row.path("tipo").asText().equals("atributo") ? "parent" : "child");
                lost(row.path("sku").asText());
            } else if (path.equals("/v1/produto_imagem")) {
                long productId = LojaIntegradaPublicationStore.resourceId(payload.path("produto").asText());
                assertThat(products.get(productId).path("tipo").asText()).isNotEqualTo("atributo_opcao");
                var persisted = row.deepCopy();
                persisted.put("imagem_id", id + 10000);
                persisted.remove("imagem_url");
                images.put(id, persisted);
                lost("image");
            } else {
                throw new AssertionError(path);
            }
            return row.deepCopy();
        }

        private JsonNode update(String path, ObjectNode payload) {
            if (path.contains("/grade_variacao/")) {
                long parentId = requireImageAssociationParent(path);
                var segments = path.split("/");
                assertThat(payload.path("imagens_ids")).allSatisfy(image ->
                        assertThat(images.values()).anyMatch(candidate ->
                                candidate.path("imagem_id").asLong() == image.asLong()
                                        && candidate.path("produto").asText().equals("/api/v1/produto/" + parentId)));
                assertThat(grades.values().stream().flatMap(grade -> grade.path("variacoes").valueStream()))
                        .anyMatch(option -> option.path("id").asLong() == Long.parseLong(segments[5]));
                imageAssociations.put(path, payload.deepCopy());
                associationWrites++;
                lost("association");
                return json.createObjectNode();
            }
            long id = LojaIntegradaPublicationStore.resourceId(path);
            if (path.startsWith("/v1/produto_preco/")) {
                assertThat(payload.path("cheio").isNumber()).isTrue();
                assertThat(payload.path("sob_consulta").asBoolean(true)).isFalse();
                assertThat(payload.path("promocional").isNull()).isTrue();
                prices.put(id, payload.path("cheio").decimalValue());
                priceWrites.merge(id, 1, Integer::sum);
            } else if (path.startsWith("/v1/produto_estoque/")) {
                assertThat(payload.path("gerenciado").asBoolean()).isTrue();
                assertThat(payload.path("situacao_em_estoque").asInt(-1)).isZero();
                assertThat(payload.path("situacao_sem_estoque").asInt()).isEqualTo(-1);
                stock.put(id, payload.path("quantidade").asLong());
            } else if (path.startsWith("/v1/produto/")) {
                var previous = products.get(id);
                if (previous.path("tipo").asText().equals("atributo")) {
                    assertThat(payload.path("grades")).isEqualTo(previous.path("grades"));
                }
                if (previous.path("tipo").asText().equals("atributo_opcao")) {
                    assertThat(payload.path("variacoes")).isEqualTo(previous.path("variacoes"));
                }
                if (previous.has("apelido")) {
                    assertThat(payload.path("apelido").asText()).isEqualTo(previous.path("apelido").asText());
                }
                if (payload.path("ativo").asBoolean() && !payload.path("tipo").asText().equals("atributo")) {
                    assertThat(prices).containsKey(id);
                }
                products.put(id, payload.deepCopy().put("id", id));
            } else throw new AssertionError(path);
            return json.createObjectNode();
        }

        private long requireImageAssociationParent(String path) {
            long parentId = Long.parseLong(path.split("/")[3]);
            var product = products.get(parentId);
            if (product == null || !product.path("tipo").asText().equals("atributo")) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Produto não encontrado.");
            }
            return parentId;
        }

        private void lost(String action) {
            if (action.equals(cutAfter)) {
                cutAfter = null;
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta simulada perdida.");
            }
        }

        private ObjectNode listing(Iterable<ObjectNode> values) {
            var response = json.createObjectNode();
            response.putObject("meta").putNull("next");
            var objects = response.putArray("objects");
            values.forEach(value -> objects.add(value.deepCopy()));
            return response;
        }
    }
}
