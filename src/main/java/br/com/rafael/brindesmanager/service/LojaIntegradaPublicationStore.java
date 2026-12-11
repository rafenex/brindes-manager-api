package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Component
@RequiredArgsConstructor
class LojaIntegradaPublicationStore {
    static final String PRODUCTS = "/v1/produto";
    static final String IMAGES = "/v1/produto_imagem";
    static final String SEO = "/v1/seo";
    private static final String GRADES = "/v1/grades";
    private static final String COLOR_GRADE_NAME = "Brindes Manager - Cor";
    private static final List<String> PRODUCT_FIELDS = List.of("sku", "nome", "tipo", "ativo", "id_externo",
            "apelido", "descricao_completa", "mpn", "ncm", "gtin", "destaque", "peso", "altura", "largura",
            "profundidade", "usado", "categorias", "marca", "removido", "grades", "pai", "variacoes", "url_video_youtube");

    record Session(String token, Runnable renew) {
        @Override
        public String toString() {
            return "Loja Integrada publication session";
        }
    }

    private final LojaIntegradaClient http;
    private final ObjectMapper json;

    JsonNode read(Session session, long id) {
        return get(session, PRODUCTS + "/" + id + "?description_html=1", "consultar produto");
    }

    JsonNode readIfPresent(Session session, long id) {
        try {
            return read(session, id);
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return null;
            }
            throw failure;
        }
    }

    JsonNode findSku(Session session, String sku) {
        return single(list(session, PRODUCTS + "?sku=" + URLEncoder.encode(sku, StandardCharsets.UTF_8), "consultar SKU")
                .stream().filter(item -> sku.equalsIgnoreCase(item.path("sku").asText())).toList(), "SKU");
    }

    long category(Session session, String name) {
        String path = "/v1/categoria";
        var found = named(list(session, path, "consultar categorias"), name, "categoria");
        return found != null ? id(found)
                : id(post(session, path, json.createObjectNode().put("nome", name).put("descricao", name)
                         .putNull("categoria_pai"), "criar categoria"));
    }

    long colorGrade(Session session) {
        var found = named(list(session, GRADES, "consultar grades"), COLOR_GRADE_NAME, "grade");
        return found != null ? id(found)
                : id(post(session, GRADES, json.createObjectNode().put("nome", COLOR_GRADE_NAME)
                        .put("nome_visivel", "Cor"), "criar grade"));
    }

    String option(Session session, long grade, String name) {
        var options = gradeOptions(session, grade);
        if (!options.isArray()) throw invalid("A Loja Integrada não informou as opções da grade.");
        var values = new ArrayList<JsonNode>();
        options.forEach(values::add);
        var found = named(values, name, "opção");
        String path = "/v1/grade/" + grade + "/variacao";
        long option = found != null ? id(found) : id(post(session, path, json.createObjectNode().put("nome", name), "criar opção"));
        return "/api" + path + "/" + option;
    }

    ObjectNode productPayload(JsonNode previous) {
        var payload = json.createObjectNode();
        if (previous != null) {
            for (String field : PRODUCT_FIELDS) {
                if (previous.has(field)) payload.set(field, previous.get(field));
            }
        }
        return payload;
    }

    void updateProduct(Session session, JsonNode previous, ObjectNode desired, String operation) {
        if (!productPayload(previous).equals(desired)) {
            put(session, PRODUCTS + "/" + id(previous), desired, operation);
        }
    }

    void syncSeo(Session session, long seoId, String title, String description) {
        String desiredTitle = Objects.toString(title, "").strip();
        String desiredDescription = Objects.toString(description, "").strip();
        if (desiredTitle.isEmpty() && desiredDescription.isEmpty()) {
            return;
        }
        var current = get(session, SEO + "/" + seoId, "consultar SEO");
        String remoteTitle = current.path("title").asText("").strip();
        String remoteDescription = current.path("description").asText("").strip();
        if (desiredTitle.equals(remoteTitle) && desiredDescription.equals(remoteDescription)) {
            return;
        }
        var payload = json.createObjectNode()
                .put("title", desiredTitle)
                .put("description", desiredDescription);
        if (current.has("keyword") && !current.path("keyword").isNull()) {
            payload.put("keyword", current.path("keyword").asText(""));
        }
        put(session, SEO + "/" + seoId, payload, "atualizar SEO");
    }

    void updatePriceAndStock(Session session, JsonNode previous, BigDecimal amount, Long quantity) {
        var remotePrice = get(session, "/v1/produto_preco/" + id(previous), "consultar preço");
        BigDecimal current = decimal(remotePrice.path("cheio"));
        if (current == null || amount.compareTo(current) != 0) {
            var payload = json.createObjectNode().put("cheio", amount);
            payload.put("sob_consulta", remotePrice.path("sob_consulta").asBoolean());
            payload.put("promocional", decimal(remotePrice.path("promocional")));
            if (remotePrice.hasNonNull("custo")) payload.put("custo", decimal(remotePrice.path("custo")));
            put(session, "/v1/produto_preco/" + id(previous), payload, "atualizar preço");
        }
        if (quantity != null) {
            var remoteStock = get(session, "/v1/produto_estoque/" + id(previous), "consultar estoque");
            if (!remoteStock.path("gerenciado").asBoolean() || remoteStock.path("quantidade").asLong(-1) != quantity) {
                var payload = json.createObjectNode().put("gerenciado", true).put("quantidade", quantity);
                payload.put("situacao_em_estoque", remoteStock.path("situacao_em_estoque").asInt(0));
                payload.put("situacao_sem_estoque", remoteStock.path("situacao_sem_estoque").asInt(-1));
                put(session, "/v1/produto_estoque/" + id(previous), payload, "atualizar estoque");
            }
        }
    }

    private static BigDecimal decimal(JsonNode value) {
        if (value.isMissingNode() || value.isNull() || value.asText().isBlank()) return null;
        try {
            return new BigDecimal(value.asText());
        } catch (NumberFormatException exception) {
            throw invalid("A Loja Integrada informou um preço inválido.");
        }
    }

    JsonNode gradeOptions(Session session, long grade) {
        return get(session, GRADES + "/" + grade, "consultar opções").path("variacoes");
    }

    void price(Session session, long product, java.math.BigDecimal price) {
        put(session, "/v1/produto_preco/" + product, json.createObjectNode().put("cheio", price)
                .put("sob_consulta", false).putNull("promocional"), "atualizar preço");
    }

    void stock(Session session, long product, Long stock) {
        if (stock == null) return;
        put(session, "/v1/produto_estoque/" + product, json.createObjectNode().put("gerenciado", true)
                .put("quantidade", stock).put("situacao_em_estoque", 0).put("situacao_sem_estoque", -1), "atualizar estoque");
    }

    List<JsonNode> images(Session session, long product) {
        return list(session, IMAGES + "?produto=" + product, "consultar imagens")
                .stream().filter(node -> Objects.equals(resourceId(node.path("produto").asText()), product)).toList();
    }

    JsonNode upload(Session session, long product, String url, int position) {
        String path = URI.create(url).getPath().toLowerCase(Locale.ROOT);
        String mime = path.endsWith(".png") ? "image/png" : path.endsWith(".webp") ? "image/webp"
                : path.endsWith(".gif") ? "image/gif" : "image/jpeg";
        return post(session, IMAGES, json.createObjectNode().put("produto", uri(product)).put("imagem_url", url)
                .put("principal", position == 0).put("posicao", position).put("mime", mime), "enviar imagem");
    }

    long associationImageId(Session session, JsonNode image) {
        long asset = image.path("imagem_id").asLong();
        if (asset > 0) return asset;

        long resource = image.path("id").asLong();
        if (resource <= 0) {
            Long resourceFromUri = resourceId(image.path("resource_uri").asText());
            if (resourceFromUri == null) throw invalid("A Loja Integrada não identificou a imagem do produto.");
            resource = resourceFromUri;
        }
        asset = get(session, IMAGES + "/" + resource, "consultar imagem do produto").path("imagem_id").asLong();
        if (asset <= 0) throw invalid("A Loja Integrada não informou o ID da imagem para associação à grade.");
        return asset;
    }

    void associateImages(Session session, long parent, long option, List<Long> imageIds) {
        associateImages(session, parent, option, imageIds, false);
    }

    void associateImages(Session session, long parent, long option, List<Long> imageIds, boolean replace) {
        // The API resolves this segment as the parent product despite the OpenAPI parameter name.
        String path = IMAGES + "/" + parent + "/grade_variacao/" + option;
        var response = get(session, path, "consultar imagens da opção de grade").path("imagens_ids");
        if (!response.isArray()) throw invalid("A Loja Integrada não informou as imagens vinculadas à opção de grade.");
        var linked = new LinkedHashSet<Long>();
        for (var image : response) {
            if (!image.isIntegralNumber() || !image.canConvertToLong() || image.asLong() <= 0) {
                throw invalid("A Loja Integrada devolveu um vínculo de imagem inválido.");
            }
            linked.add(image.asLong());
        }
        var desired = new LinkedHashSet<Long>();
        if (!replace) desired.addAll(linked);
        desired.addAll(imageIds);
        if (!linked.equals(desired)) {
            var payload = json.createObjectNode();
            var ids = payload.putArray("imagens_ids");
            desired.forEach(ids::add);
            put(session, path, payload, "associar imagens à opção de grade");
        }
    }

    JsonNode post(Session session, String path, ObjectNode payload, String operation) {
        session.renew().run();
        return http.publicationRequest(session.token(), "POST", path, payload, operation);
    }

    void put(Session session, String path, ObjectNode payload, String operation) {
        session.renew().run();
        http.publicationRequest(session.token(), "PUT", path, payload, operation);
    }

    private JsonNode get(Session session, String path, String operation) {
        session.renew().run();
        return http.publicationRequest(session.token(), "GET", path, null, operation);
    }

    private List<JsonNode> list(Session session, String path, String operation) {
        var entries = new ArrayList<JsonNode>();
        int offset = 0;
        for (int page = 0; page < 100; page++) {
            var response = get(session, path + (path.contains("?") ? "&" : "?") + "limit=100&offset=" + offset, operation);
            var objects = response.path("objects");
            if (!objects.isArray()) throw invalid("Lista inválida da Loja Integrada ao " + operation + ".");
            objects.forEach(entries::add);
            if (objects.isEmpty() || !response.path("meta").hasNonNull("next")) return entries;
            offset += objects.size();
        }
        throw invalid("A consulta paginada excedeu o limite de segurança ao " + operation + ".");
    }

    static long id(JsonNode node) {
        long id = node.path("id").asLong(0);
        if (id <= 0) throw invalid("A Loja Integrada não informou um identificador válido.");
        return id;
    }

    static String uri(long id) {
        return "/api" + PRODUCTS + "/" + id;
    }

    static Long resourceId(String uri) {
        String value = uri.replaceFirst("/+$", "");
        try {
            long id = Long.parseLong(value.substring(value.lastIndexOf('/') + 1));
            return id > 0 ? id : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, reason);
    }

    private static JsonNode named(List<JsonNode> nodes, String name, String type) {
        return single(nodes.stream().filter(node -> name.strip().equalsIgnoreCase(node.path("nome").asText().strip())).toList(), type);
    }

    private static JsonNode single(List<JsonNode> nodes, String kind) {
        if (nodes.size() > 1) throw conflict("Há mais de um registro correspondente para " + kind + " na Loja Integrada.");
        return nodes.isEmpty() ? null : nodes.getFirst();
    }
}
