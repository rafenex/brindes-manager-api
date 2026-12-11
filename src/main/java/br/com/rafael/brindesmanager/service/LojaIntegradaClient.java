package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class LojaIntegradaClient {
    public enum Outcome { CONNECTED, REJECTED, RATE_LIMITED, UNAVAILABLE, INVALID_RESPONSE }

    private static final Logger log = LoggerFactory.getLogger(LojaIntegradaClient.class);
    private static final Pattern CREDENTIAL_FIELD = Pattern.compile(
            "(?i)([\"']?\\b(?:authorization|personal[-_ ]?token|access[-_ ]?token|token|"
            + "chave[-_ ]?(?:api|aplicacao)|aplicacao|api[-_ ]?key|password|senha)\\b[\"']?\\s*[:=]\\s*)"
            + "(\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|(?:(?:basic|bearer)\\s+)?[^\\s,;&}]+)");

    private static final URI BASE = URI.create("https://api.awsli.com.br");
    private static final URI PRODUCTS = URI.create("https://api.awsli.com.br/v1/produto");
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 100;
    private static final int MAX_PRODUCTS = 5000;
    private static final int MAX_VARIANTS = 25000;

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final LojaRequestGate gate;

    @Autowired
    public LojaIntegradaClient(ObjectMapper mapper, LojaRequestGate gate) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build(), mapper, gate);
    }

    LojaIntegradaClient(HttpClient http, ObjectMapper mapper) {
        this(http, mapper, null);
    }

    private LojaIntegradaClient(HttpClient http, ObjectMapper mapper, LojaRequestGate gate) {
        this.http = http;
        this.mapper = mapper;
        this.gate = gate;
    }

    public record Category(long id, String name) {}

    public record Image(String url, boolean principal, int position) {}

    public record Product(long id, String sku, String name, String description, boolean active, boolean removed,
                          List<Long> categoryIds, List<Image> images, BigDecimal price,
                          List<Product> children) {}

    public record Catalog(List<Category> categories, List<Product> products) {}

    public record CatalogResult(Outcome outcome, Catalog catalog) {}

    public Outcome test(String token) {
        if (!transportAllowed()) {
            return Outcome.UNAVAILABLE;
        }
        try {
            return switch (get(PRODUCTS, token).status()) {
                case 200 -> Outcome.CONNECTED;
                case 401, 403 -> Outcome.REJECTED;
                case 429 -> Outcome.RATE_LIMITED;
                default -> Outcome.UNAVAILABLE;
            };
        } catch (LojaRequestGate.Limited exception) {
            return Outcome.RATE_LIMITED;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Outcome.UNAVAILABLE;
        } catch (IOException | IllegalArgumentException exception) {
            return Outcome.UNAVAILABLE;
        }
    }

    /**
     * Reads the whole store catalog using only GET requests.
     */
    public CatalogResult readCatalog(String token) {
        if (!transportAllowed()) {
            return new CatalogResult(Outcome.UNAVAILABLE, null);
        }
        try {
            var categories = readCategories(token);
            if (categories.outcome() != Outcome.CONNECTED) {
                return new CatalogResult(categories.outcome(), null);
            }
            var listing = readProducts(token);
            if (listing.outcome() != Outcome.CONNECTED) {
                return new CatalogResult(listing.outcome(), null);
            }
            var childIds = new HashSet<Long>();
            for (var product : listing.products()) {
                childIds.addAll(product.childIds());
                if (product.child()) childIds.add(product.id());
            }
            var parents = listing.products().stream().filter(product -> !childIds.contains(product.id())).toList();
            if (parents.size() > MAX_PRODUCTS) {
                return new CatalogResult(Outcome.INVALID_RESPONSE, null);
            }
            int variantCount = 0;
            var products = new ArrayList<Product>(parents.size());
            for (var parent : parents) {
                if (parent.removed()) {
                    continue;
                }
                var detail = detail(token, parent.id());
                if (detail.outcome() != Outcome.CONNECTED) {
                    return new CatalogResult(detail.outcome(), null);
                }
                var children = new ArrayList<Product>();
                for (var childId : detail.childIds()) {
                    if (++variantCount > MAX_VARIANTS) {
                        return new CatalogResult(Outcome.INVALID_RESPONSE, null);
                    }
                    var child = detail(token, childId);
                    if (child.outcome() != Outcome.CONNECTED) {
                        return new CatalogResult(child.outcome(), null);
                    }
                    if (!child.product().removed()) {
                        children.add(child.product());
                    }
                }
                products.add(new Product(detail.product().id(), detail.product().sku(), detail.product().name(),
                        detail.product().description(), detail.product().active(), detail.product().removed(),
                        detail.product().categoryIds(), detail.product().images(), detail.product().price(),
                        List.copyOf(children)));
            }
            return new CatalogResult(Outcome.CONNECTED, new Catalog(List.copyOf(categories.categories()), List.copyOf(products)));
        } catch (LojaRequestGate.Limited exception) {
            return new CatalogResult(Outcome.RATE_LIMITED, null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new CatalogResult(Outcome.UNAVAILABLE, null);
        } catch (IOException | IllegalArgumentException exception) {
            return new CatalogResult(Outcome.INVALID_RESPONSE, null);
        }
    }

    private record Listing(Outcome outcome, List<ListedProduct> products) {}

    private record ListedProduct(long id, List<Long> childIds, boolean removed, boolean child) {}

    private record Detail(Outcome outcome, Product product, List<Long> childIds) {}

    private record Categories(Outcome outcome, List<Category> categories) {}

    private record Response(int status, byte[] body) {}

    private Listing readProducts(String token) throws IOException, InterruptedException {
        var products = new ArrayList<ListedProduct>();
        for (int page = 0; page < MAX_PAGES; page++) {
            var response = get(URI.create(PRODUCTS + "?limit=" + PAGE_SIZE + "&offset=" + (page * PAGE_SIZE)), token);
            var outcome = outcome(response.status());
            if (outcome != Outcome.CONNECTED) {
                return new Listing(outcome, List.of());
            }
            var objects = json(response).path("objects");
            if (!objects.isArray()) {
                return new Listing(Outcome.INVALID_RESPONSE, List.of());
            }
            if (objects.isEmpty()) {
                break;
            }
            for (var object : objects) {
                if (!object.path("id").canConvertToLong()) {
                    return new Listing(Outcome.INVALID_RESPONSE, List.of());
                }
                products.add(new ListedProduct(object.path("id").longValue(), productIds(object.path("filhos")),
                        object.path("removido").asBoolean(false), object.hasNonNull("pai")));
                if (products.size() > MAX_PRODUCTS + MAX_VARIANTS) {
                    return new Listing(Outcome.INVALID_RESPONSE, List.of());
                }
            }
            if (objects.size() < PAGE_SIZE) {
                break;
            }
        }
        return new Listing(Outcome.CONNECTED, List.copyOf(products));
    }

    private Categories readCategories(String token) throws IOException, InterruptedException {
        var categories = new ArrayList<Category>();
        for (int page = 0; page < MAX_PAGES; page++) {
            var response = get(URI.create(BASE + "/v1/categoria?limit=" + PAGE_SIZE + "&offset=" + (page * PAGE_SIZE)), token);
            var outcome = outcome(response.status());
            if (outcome != Outcome.CONNECTED) {
                return new Categories(outcome, List.of());
            }
            var objects = json(response).path("objects");
            if (!objects.isArray()) {
                return new Categories(Outcome.INVALID_RESPONSE, List.of());
            }
            if (objects.isEmpty()) {
                break;
            }
            for (var object : objects) {
                var name = text(object, "nome");
                if (object.path("id").canConvertToLong() && name != null) {
                    categories.add(new Category(object.path("id").longValue(), name));
                }
            }
            if (objects.size() < PAGE_SIZE) {
                break;
            }
        }
        return new Categories(Outcome.CONNECTED, List.copyOf(categories));
    }

    private Detail detail(String token, long id) throws IOException, InterruptedException {
        var response = get(URI.create(PRODUCTS + "/" + id + "?description_html=1"), token);
        var outcome = outcome(response.status());
        if (outcome != Outcome.CONNECTED) {
            return new Detail(outcome, null, List.of());
        }
        var node = json(response);
        if (!node.path("id").canConvertToLong()) {
            return new Detail(Outcome.INVALID_RESPONSE, null, List.of());
        }
        var price = price(node);
        return new Detail(Outcome.CONNECTED, new Product(node.path("id").longValue(), text(node, "sku"),
                text(node, "nome"), text(node, "descricao_completa"), node.path("ativo").asBoolean(false),
                node.path("removido").asBoolean(false), categoryIds(node.path("categorias")), images(node), price,
                List.of()), productIds(node.path("filhos")));
    }

    private static BigDecimal price(JsonNode node) {
        if (node.path("preco_sob_consulta").asBoolean(false)) {
            return null;
        }
        var promotional = node.path("preco_promocional");
        if (promotional.isNumber() && promotional.decimalValue().signum() >= 0) {
            return promotional.decimalValue();
        }
        var full = node.path("preco_cheio");
        return full.isNumber() && full.decimalValue().signum() >= 0 ? full.decimalValue() : null;
    }

    private List<Image> images(JsonNode node) {
        var images = new ArrayList<Image>();
        addImages(images, node.path("imagens"));
        if (images.isEmpty()) {
            addImages(images, mapper.createArrayNode().add(node.path("imagem_principal")));
        }
        images.sort(Comparator.comparing(Image::principal).reversed().thenComparingInt(Image::position));
        return List.copyOf(images);
    }

    private static void addImages(List<Image> images, JsonNode array) {
        if (!array.isArray()) {
            return;
        }
        for (var item : array) {
            var url = https(text(item, "grande"));
            if (url == null) url = https(text(item, "media"));
            if (url == null) url = https(text(item, "pequena"));
            if (url == null) continue;
            int position = 0;
            try {
                position = Integer.parseInt(item.path("posicao").asText("0"));
            } catch (NumberFormatException ignored) {
                position = images.size();
            }
            images.add(new Image(url, item.path("principal").asBoolean(false), position));
        }
    }

    private static String https(String url) {
        if (url == null) return null;
        try {
            var uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    ? url : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static List<Long> productIds(JsonNode array) {
        if (!array.isArray()) return List.of();
        var ids = new ArrayList<Long>();
        for (var item : array) {
            var id = lastId(item.asText(null));
            if (id != null) ids.add(id);
        }
        return List.copyOf(ids);
    }

    private static List<Long> categoryIds(JsonNode array) {
        if (!array.isArray()) return List.of();
        var ids = new ArrayList<Long>();
        for (var item : array) {
            var id = lastId(item.asText(null));
            if (id != null) ids.add(id);
        }
        return List.copyOf(ids);
    }

    private static Long lastId(String uri) {
        if (uri == null) return null;
        var value = uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
        int slash = value.lastIndexOf('/');
        try {
            return Long.parseLong(value.substring(slash + 1));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static String text(JsonNode node, String key) {
        var value = node.path(key).textValue();
        return value == null || value.isBlank() ? null : value.strip();
    }

    private JsonNode json(Response response) throws IOException {
        return mapper.readTree(response.body());
    }

    private static Outcome outcome(int status) {
        return switch (status) {
            case 200 -> Outcome.CONNECTED;
            case 401, 403 -> Outcome.REJECTED;
            case 429 -> Outcome.RATE_LIMITED;
            default -> Outcome.UNAVAILABLE;
        };
    }

    private Response get(URI uri, String token) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Basic " + token)
                .header("Accept", "application/json")
                .GET().build();
        var response = send(request, token);
        return new Response(response.statusCode(), response.body());
    }

    JsonNode publicationRequest(String token, String method, String path, JsonNode payload, String operation) {
        if (!transportAllowed()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Transporte da Loja Integrada indisponível.");
        }
        try {
            var request = HttpRequest.newBuilder(BASE.resolve(path)).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Basic " + token).header("Accept", "application/json");
            if (payload == null) {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                request.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)));
            }
            var response = send(request.build(), token);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                if (response.body().length == 0) return mapper.createObjectNode();
                var body = mapper.readTree(response.body());
                if (body != null && body.isObject()) return body;
            } else {
                log.warn("Loja Integrada rejeitou a operação '{}': HTTP {}, corpo={}",
                        operation, status, publicationErrorBody(response.body(), token));
            }
            throw switch (status) {
                case 401, 403 -> new ResponseStatusException(HttpStatus.CONFLICT, "A Loja Integrada recusou a credencial.");
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro não encontrado na Loja Integrada ao " + operation + ".");
                case 429 -> new LojaRequestGate.Limited(retrySeconds(response));
                case 400, 409, 422 -> new ResponseStatusException(HttpStatus.CONFLICT, "A Loja Integrada rejeitou a operação de " + operation + ".");
                default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Falha da Loja Integrada ao " + operation + ".");
            };
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Comunicação interrompida ao " + operation + ".");
        } catch (IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta indisponível ao " + operation + ".");
        }
    }

    private HttpResponse<byte[]> send(HttpRequest request, String token) throws IOException, InterruptedException {
        if (gate != null) gate.acquire(token);
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (gate != null && response.statusCode() == 429) gate.block(token, retrySeconds(response));
        return response;
    }

    private static long retrySeconds(HttpResponse<?> response) {
        return LojaRequestGate.retrySeconds(response.headers() == null
                ? null : response.headers().firstValue("Retry-After").orElse(null), Instant.now());
    }

    private String publicationErrorBody(byte[] bytes, String token) throws IOException {
        if (bytes == null || bytes.length == 0) return "(vazio)";
        String body = new String(bytes, StandardCharsets.UTF_8);
        if (!token.isEmpty()) {
            String quotedToken = mapper.writeValueAsString(token);
            body = body.replace(quotedToken.substring(1, quotedToken.length() - 1), "[oculto]")
                    .replace(URLEncoder.encode(token, StandardCharsets.UTF_8), "[oculto]")
                    .replace(token, "[oculto]");
        }
        return CREDENTIAL_FIELD.matcher(body).replaceAll("$1\"[oculto]\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }

    private static boolean transportAllowed() {
        return System.getProperty("jdk.httpclient.HttpClient.log", "").isBlank()
                && System.getProperty("javax.net.debug") == null
                && !Boolean.getBoolean("jdk.internal.httpclient.debug")
                && !Boolean.getBoolean("jdk.httpclient.enableAllMethodRetry")
                && Boolean.getBoolean("jdk.httpclient.disableRetryConnect")
                && "1".equals(System.getProperty("jdk.httpclient.redirects.retrylimit"));
    }
}
