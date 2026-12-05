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
import org.springframework.test.context.TestPropertySource;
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

@TestPropertySource(properties = "app.loja.batch.enabled=false")
class LojaPublicationIntegrationTest extends CatalogIntegrationSupport {
    private static final String SETTINGS = "/api/integrations/loja-integrada";
    private static final String IMAGE = "https://example.test/catalog-image.png";

    @MockitoBean private LojaIntegradaClient client;
    @Autowired private ObjectMapper json;
    @Autowired private LojaBatchService batches;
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
        settingsCompanies.forEach(company -> jdbc.update("delete from loja_batch_jobs where company_id = ?", company));
        settingsCompanies.forEach(company -> jdbc.update("delete from loja_integrada_settings where company_id = ?", company));
    }

    @Test
    void detectsAmbiguousOptionsBeforeAnyExternalRequest() {
        var owner = fixture();
        configure(owner, "test-token-options");
        long product = grouped(owner);
        jdbc.update("""
                update catalog_company_variants cv set color='Azul'
                from catalog_variants v where cv.company_id=? and cv.variant_id=v.id and v.product_id=?
                """, owner.company(), product);
        var preview = batches.preview(owner.company(), List.of(product), null);
        assertThat(preview.eligible()).isZero();
        assertThat(preview.issues().getFirst().reason()).contains("nome comercial", "GROUP-A", "GROUP-B");
        assertThat(publish(owner, product).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(store.tokens).isEmpty();

        jdbc.update("""
                update catalog_company_variants cv set commercial_name='Azul petróleo'
                where company_id=? and display_reference='GROUP-B'
                """, owner.company());
        assertThat(batches.preview(owner.company(), List.of(product), null).eligible()).isEqualTo(1);
        assertThat(publish(owner, product).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.productCreations).anySatisfy(child -> {
            assertThat(child.path("sku").asText()).isEqualTo("GROUP-B");
            assertThat(child.path("nome").asText()).isEqualTo("Azul petróleo");
        });
    }

    @Test
    void usesCatalogFiltersAndPricesOnlyProductsWithoutPrice() {
        var owner = fixture();
        configure(owner, "test-token-batch-price");
        long unpriced = simple(owner);
        long priced = grouped(owner);
        jdbc.update("update catalog_company_products set sale_price=null where company_id=? and product_id=?",
                owner.company(), unpriced);
        jdbc.update("""
                update catalog_company_variants cv set source_price=10 from catalog_variants v
                where cv.variant_id=v.id and cv.company_id=? and v.product_id=?
                """, owner.company(), unpriced);
        var selected = call(owner.token(), HttpMethod.GET, "/api/catalog/batch/selection?priced=false", null);
        assertThat(selected.getBody()).extracting(JsonNode::asLong).containsExactly(unpriced);
        var initial = call(owner.token(), HttpMethod.POST, "/api/catalog/batch/preview", Map.of("ids", List.of(unpriced, priced)));
        assertThat(initial.getBody().path("unpriced").asInt()).isEqualTo(1);
        assertThat(call(owner.token(), HttpMethod.POST, "/api/catalog/batch/jobs", Map.of("ids", List.of(unpriced, priced)))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var preview = call(owner.token(), HttpMethod.POST, "/api/catalog/batch/preview",
                Map.of("ids", List.of(unpriced, priced), "markupPercent", 150));
        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getBody().path("eligible").asInt()).isEqualTo(2);
        assertThat(preview.getBody().path("alreadyPublished").asInt()).isZero();
        assertThat(preview.getBody().path("prices")).anySatisfy(item ->
                assertThat(item.path("salePrice").decimalValue()).isEqualByComparingTo("25.00"));
        assertThat(jdbc.queryForObject("select sale_price from catalog_company_products where company_id=? and product_id=?",
                BigDecimal.class, owner.company(), unpriced)).isNull();
        var result = call(owner.token(), HttpMethod.POST, "/api/catalog/batch/jobs",
                Map.of("ids", List.of(unpriced, priced), "markupPercent", 150));
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getBody().path("pending").asInt()).isEqualTo(2);
        assertThat(result.getBody().path("skipped").asInt()).isZero();
        assertThat(result.getBody().path("failed").asInt()).isZero();
        assertThat(jdbc.queryForObject("select sale_price from catalog_company_products where company_id=? and product_id=?",
                BigDecimal.class, owner.company(), unpriced)).isEqualByComparingTo("25.00");
        assertThat(jdbc.queryForObject("select sale_price from catalog_company_products where company_id=? and product_id=?",
                BigDecimal.class, owner.company(), priced)).isEqualByComparingTo("24.50");
        assertThat(store.tokens).isEmpty();
    }

    @Test
    void persistsBatchProgressAndRetriesOnlyFailures() {
        var owner = fixture();
        var other = fixture();
        configure(owner, "test-token-batch");
        long simple = simple(owner);
        long grouped = grouped(owner);
        String jobs = "/api/catalog/batch/jobs";
        var selection = Map.of("ids", List.of(simple, grouped));
        assertThat(call(owner.token(), HttpMethod.POST, "/api/catalog/batch/preview", selection)
                .getBody().path("eligible").asInt()).isEqualTo(2);
        var start = call(owner.token(), HttpMethod.POST, jobs, selection);
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.OK);
        long id = start.getBody().path("id").asLong();
        assertThat(call(owner.token(), HttpMethod.GET, jobs, null).getBody()).extracting(row -> row.path("id").asLong()).contains(id);
        assertThat(call(other.token(), HttpMethod.GET, jobs, null).getBody()).isEmpty();
        assertThat(store.tokens).isEmpty();
        assertThat(call(other.token(), HttpMethod.GET, jobs + "/" + id, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(asRegularUser(owner.user()), HttpMethod.GET, jobs + "/" + id, null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        batches.control(owner.company(), id, "pause");
        batches.processNext();
        assertThat(store.tokens).isEmpty();
        batches.control(owner.company(), id, "resume");

        store.limitSeconds = 17;
        batches.processNext();
        assertThat(batches.progress(owner.company(), id).pending()).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                select next_attempt > now()+interval '10 seconds' from loja_batch_items where job_id=? and product_id=?
                """, Boolean.class, id, simple)).isTrue();
        jdbc.update("""
                update loja_batch_items set state='RUNNING',lease_until=now()-interval '1 second'
                where job_id=? and product_id=?
                """, id, simple);
        batches.processNext();
        assertThat(batches.progress(owner.company(), id).published()).isEqualTo(1);
        store.cutAfter = "GROUP-A";
        batches.processNext();
        assertThat(batches.progress(owner.company(), id).failed()).isEqualTo(1);
        batches.control(owner.company(), id, "retry");
        batches.processNext();
        var finished = batches.progress(owner.company(), id);
        assertThat(finished.state()).isEqualTo("DONE");
        assertThat(finished.published()).isEqualTo(2);
        assertThat(store.productCreations).hasSize(4);
        assertThat(batches.preview(owner.company(), List.of(simple, grouped), null).alreadyPublished()).isEqualTo(2);
    }

    @Test
    void skipsIneligibleProductsAndCancelsTheRemainingSelection() {
        var owner = fixture();
        configure(owner, "test-token-batch-cancel");
        long eligible = simple(owner);
        long unpriced = grouped(owner);
        jdbc.update("update catalog_company_products set sale_price=null where company_id=? and product_id=?",
                owner.company(), unpriced);
        var job = batches.start(owner.company(), List.of(eligible, unpriced), null);
        assertThat(job.pending()).isEqualTo(1);
        assertThat(job.skipped()).isEqualTo(1);
        assertThat(job.issues()).hasSize(1);
        var canceled = batches.control(owner.company(), job.id(), "cancel");
        assertThat(canceled.pending()).isZero();
        assertThat(canceled.canceled()).isEqualTo(1);
        batches.processNext();
        assertThat(store.tokens).isEmpty();
    }

    @Test
    void updatesAndWithdrawsLinkedProductsThroughTheSameQueue() {
        var owner = fixture();
        var other = fixture();
        configure(owner, "test-token-update");
        long unpublished = simple(owner);
        long product = grouped(owner);
        jdbc.update("update catalog_variants set height=10.5, width=0 where product_id=?", product);
        jdbc.update("update catalog_variants set weight_grams=194 where id=(select max(id) from catalog_variants where product_id=?)",
                product);
        assertThat(publish(owner, product).getStatusCode()).isEqualTo(HttpStatus.OK);
        var root = store.products.values().stream().filter(row -> row.path("tipo").asText().equals("atributo"))
                .findFirst().orElseThrow();
        long remote = root.path("id").asLong();
        assertThat(root.path("descricao_completa").asText()).contains("Altura: 10,5 cm", "Peso aproximado: 194 g",
                "Preço unitário estimado").doesNotContain("Largura", "Área de gravação");
        var linkedIds = new java.util.HashSet<>(store.products.keySet());
        var originalPrices = Map.copyOf(store.priceWrites);
        int writes = store.productWrites;
        int gallerySize = store.images.size();
        var path = "/api/catalog/batch";
        var selection = Map.of("ids", List.of(product, unpublished));
        jdbc.update("""
                update catalog_company_variants
                set confirmation_status='UNCONFIRMED', stock_reported_in_latest=false, source_stock=99
                where company_id=? and source_stock=3
                  and variant_id in (select id from catalog_variants where product_id=?)
                """, owner.company(), product);
        int calls = store.tokens.size();
        var preview = call(owner.token(), HttpMethod.POST, path + "/preview/UPDATE", selection).getBody();
        assertThat(preview.path("eligible").asInt()).isEqualTo(1);
        assertThat(preview.path("unconfirmedStock").get(0).path("productId").asLong()).isEqualTo(product);
        assertThat(call(other.token(), HttpMethod.POST, path + "/preview/UPDATE", selection).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(store.tokens).hasSize(calls);
        jdbc.update("update catalog_products set name='Novo nome' where id=?", product);
        var job = batches.start(owner.company(), List.of(product), null, LojaBatchService.Operation.UPDATE);
        batches.processNext();
        assertThat(batches.progress(owner.company(), job.id()).published()).isEqualTo(1);
        assertThat(store.products.get(remote).path("nome").asText()).isEqualTo("Novo nome");
        assertThat(store.products.keySet()).isEqualTo(linkedIds);
        assertThat(store.priceWrites).isEqualTo(originalPrices);
        assertThat(store.stock.values()).containsExactly(3L);
        assertThat(store.images).hasSize(gallerySize);
        assertThat(store.productWrites).isEqualTo(writes + linkedIds.size());
        batches.start(owner.company(), List.of(product), null, LojaBatchService.Operation.UPDATE);
        batches.processNext();
        assertThat(store.productWrites).isEqualTo(writes + linkedIds.size());
        jdbc.update("update catalog_company_products set sale_price=33.50 where company_id=? and product_id=?",
                owner.company(), product);
        jdbc.update("""
                update catalog_company_variants set source_stock=17, confirmation_status='PRESENT', stock_reported_in_latest=true
                where company_id=? and source_stock=99
                  and variant_id in (select id from catalog_variants where product_id=?)
                """, owner.company(), product);
        var inventory = batches.start(owner.company(), List.of(product), null, LojaBatchService.Operation.UPDATE);
        batches.processNext();
        assertThat(batches.progress(owner.company(), inventory.id()).published()).isEqualTo(1);
        assertThat(store.prices.values()).allSatisfy(amount -> assertThat(amount).isEqualByComparingTo("33.50"));
        assertThat(store.stock.values()).contains(17L);
        assertThat(store.productWrites).isEqualTo(writes + linkedIds.size());
        var grade = store.grades.values().iterator().next();
        var option = (ObjectNode) grade.path("variacoes").get(0);
        option.put("nome", "Alteração de grade");
        var incompatible = batches.start(owner.company(), List.of(product), null, LojaBatchService.Operation.UPDATE);
        batches.processNext();
        assertThat(batches.progress(owner.company(), incompatible.id()).issues().getFirst().reason())
                .contains("opção de grade");
        assertThat(store.productWrites).isEqualTo(writes + linkedIds.size());
        var withdrawal = batches.start(owner.company(), List.of(product), null, LojaBatchService.Operation.WITHDRAW);
        batches.processNext();
        var withdrawn = batches.progress(owner.company(), withdrawal.id());
        assertThat(withdrawn.published()).as("%s", withdrawn).isEqualTo(1);
        assertThat(store.products.get(remote).path("ativo").asBoolean()).isFalse();
        assertThat(store.products.keySet()).isEqualTo(linkedIds);
        assertThat(batches.history(owner.company()).getFirst().operation()).isEqualTo(LojaBatchService.Operation.WITHDRAW);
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

    @Test
    void republishesDeletedRemoteProductWithNewExternalId() {
        var owner = fixture();
        configure(owner, "test-token-republish-404");
        long id = simple(owner);
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        long oldExternalId = jdbc.queryForObject(
                "select external_id from loja_publications where company_id = ? and product_id = ?",
                Long.class, owner.company(), id);
        assertThat(store.products.get(oldExternalId).path("tipo").asText()).isEqualTo("normal");

        // Simulate permanent deletion in Loja Integrada (HTTP 404)
        store.products.remove(oldExternalId);

        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        long newExternalId = jdbc.queryForObject(
                "select external_id from loja_publications where company_id = ? and product_id = ?",
                Long.class, owner.company(), id);
        assertThat(newExternalId).isNotEqualTo(oldExternalId);
        assertThat(store.products.get(newExternalId).path("tipo").asText()).isEqualTo("normal");
    }

    @Test
    void preservesLinksWhenRemoteReadFailsWithServerError() {
        var owner = fixture();
        configure(owner, "test-token-500");
        long id = simple(owner);
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        long externalId = jdbc.queryForObject(
                "select external_id from loja_publications where company_id = ? and product_id = ?",
                Long.class, owner.company(), id);

        store.products.remove(externalId);
        store.failReadsWithStatus = 500;
        try {
            assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            long preservedId = jdbc.queryForObject(
                    "select external_id from loja_publications where company_id = ? and product_id = ?",
                    Long.class, owner.company(), id);
            assertThat(preservedId).isEqualTo(externalId);
        } finally {
            store.failReadsWithStatus = 0;
        }
    }

    @Test
    void skipsInvalidImageAndPublishesProductAndAllVariationsWithValidImages() {
        var owner = fixture();
        configure(owner, "test-token-invalid-image");
        long id = grouped(owner, "00708", "00708-A", "00708-B");
        variantImage(owner, id, "00708-A", "https://cdn.example.test/invalid.jpg");
        variantImage(owner, id, "00708-B", IMAGE);
        store.rejectedImageUrls.add("https://cdn.example.test/invalid.jpg");

        var response = publish(owner, id);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.images).hasSize(1);
        assertThat(store.products.values().stream()
                .filter(node -> "atributo_opcao".equals(node.path("tipo").asText()))
                .count()).isEqualTo(2);
    }

    @Test
    void skipsRejectedImageAndGradeAssociationAndCompletesAllVariations() {
        var owner = fixture();
        configure(owner, "test-token-grade-assoc");
        long id = grouped(owner, "00708-R", "00708-RA", "00708-RB");
        variantImage(owner, id, "00708-RA", "https://cdn.example.test/invalid.jpg");
        variantImage(owner, id, "00708-RB", "https://cdn.example.test/valid.jpg");
        store.rejectedImageUrls.add("https://cdn.example.test/invalid.jpg");
        store.rejectImageAssociation = true;
        try {
            var response = publish(owner, id);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody().path("warnings").get(0).asText()).contains("00708-RA", "invalid.jpg");
            assertThat(response.getBody().path("warnings").get(1).asText()).contains("associar", "00708-RB");
            assertThat(store.products.values().stream()
                    .filter(node -> "atributo_opcao".equals(node.path("tipo").asText()))
                    .count()).isEqualTo(2);
            assertThat(store.imageAssociations).isEmpty();
        } finally {
            store.rejectImageAssociation = false;
        }
        assertThat(publish(owner, id).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.products.values().stream()
                .filter(node -> "atributo_opcao".equals(node.path("tipo").asText()))
                .count()).isEqualTo(2);
        assertThat(store.imageAssociations).isNotEmpty();
    }

    @Test
    void exposesImageWarningsForSuccessfulBatchPublicationAndUpdate() {
        var owner = fixture();
        configure(owner, "test-token-batch-image-warning");
        long product = grouped(owner, "WARN", "WARN-A", "WARN-B");
        variantImage(owner, product, "WARN-B", "https://cdn.example.test/invalid.jpg");
        store.rejectedImageUrls.add("https://cdn.example.test/invalid.jpg");
        store.rejectImageAssociation = true;
        try {
            for (var operation : List.of(LojaBatchService.Operation.PUBLISH, LojaBatchService.Operation.UPDATE)) {
                var job = batches.start(owner.company(), List.of(product), null, operation);
                batches.processNext();
                var response = call(owner.token(), HttpMethod.GET, "/api/catalog/batch/jobs/" + job.id(), null).getBody();
                assertThat(response.path("published").asInt()).isEqualTo(1);
                assertThat(response.path("failed").asInt()).isZero();
                assertThat(response.path("issues").size()).isZero();
                var warning = response.path("warnings").get(0);
                assertThat(warning.path("reference").asText()).isEqualTo("WARN");
                assertThat(warning.path("reason").asText()).contains("invalid.jpg", "associar", "WARN-A");
            }
        } finally {
            store.rejectImageAssociation = false;
        }
    }

    private void variantImage(Fixture owner, long product, String reference, String url) {
        int updated = jdbc.update("""
                update catalog_company_variants cv set image_urls = jsonb_build_array(cast(? as text))
                from catalog_variants v
                where cv.variant_id = v.id and cv.company_id = ? and v.product_id = ? and cv.display_reference = ?
                """, url, owner.company(), product, reference);
        assertThat(updated).isEqualTo(1);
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
        var categories = jdbc.queryForList("select id from categories where company_id=? and name='Canecas'",
                Long.class, owner.company());
        var response = call(owner.token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", reference, "name", "Produto com variações", "description", "Descrição",
                "supplierId", supplier, categories.isEmpty() ? "newCategoryName" : "categoryId",
                categories.isEmpty() ? "Canecas" : categories.getFirst(), "salePrice", 24.50,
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
        private int productWrites;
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
        volatile int failReadsWithStatus;
        volatile boolean rejectImageAssociation;
        final java.util.Set<String> rejectedImageUrls = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private int limitSeconds;

        JsonNode exchange(String token, String method, String request, JsonNode payload) {
            tokens.add(token);
            if (limitSeconds > 0) {
                int seconds = limitSeconds;
                limitSeconds = 0;
                throw new LojaRequestGate.Limited(seconds);
            }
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
                case "/v1/produto" -> {
                    if (failReadsWithStatus == 500) {
                        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Falha da Loja Integrada ao consultar produto.");
                    }
                    var found = products.get(id);
                    if (found == null) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro não encontrado na Loja Integrada ao consultar produto.");
                    }
                    yield found.deepCopy();
                }
                case "/v1/produto_preco" -> json.createObjectNode().put("cheio", prices.get(id))
                        .put("sob_consulta", false).putNull("promocional");
                case "/v1/produto_estoque" -> json.createObjectNode().put("gerenciado", stock.containsKey(id))
                        .put("quantidade", stock.getOrDefault(id, -1L));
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
                if (rejectedImageUrls.contains(payload.path("imagem_url").asText())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A Loja Integrada rejeitou a operação de enviar imagem.");
                }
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
                if (rejectImageAssociation) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "A Loja Integrada rejeitou a operação de associar imagens à opção de grade.");
                }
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
                productWrites++;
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
