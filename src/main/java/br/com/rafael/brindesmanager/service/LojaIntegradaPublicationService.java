package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.repository.CatalogQueryRepository;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.Variant;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.Group;
import br.com.rafael.brindesmanager.repository.LojaPublicationRepository;
import br.com.rafael.brindesmanager.repository.LojaPublicationRepository.Product;
import br.com.rafael.brindesmanager.repository.LojaPublicationRepository.Status;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static br.com.rafael.brindesmanager.service.LojaIntegradaPublicationStore.*;

@Service
@RequiredArgsConstructor
public class LojaIntegradaPublicationService {
    private static final Pattern VALID_SKU = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern INVALID_SKU_CHARACTERS = Pattern.compile("[^A-Za-z0-9_-]+");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final String QUOTE_NOTICES = "<p>Preço unitário estimado. Os valores estão sujeitos à confirmação conforme "
            + "quantidade, personalização e frete.</p><p>A disponibilidade está sujeita à confirmação no fechamento do pedido.</p>";
    private record Variation(Variant product, String sku, String label) {}
    private record Delivery(String sku, boolean simple, List<Variation> variants) {}

    private final CurrentUserService currentUser;
    private final LojaIntegradaService credentials;
    private final LojaPublicationRepository publications;
    private final CatalogQueryRepository catalog;
    private final LojaIntegradaPublicationStore store;
    private final ObjectMapper mapper;
    private final NotificationService notifications;
    private final ProductSeoService seoService;

    public Status publish(long productId) {
        return publish(currentUser.getCurrentCompanyId(), productId, false, () -> {});
    }

    Status publish(long company, long productId, boolean skipPublished, Runnable heartbeat) {
        return publications.exclusively(company, renew -> {
            if (skipPublished && isPublished(company, productId)) return null;
            Product product = publications.product(company, productId);
            publications.begin(company, productId);
            try {
                Delivery delivery = validate(company, product);
                var warnings = new LinkedHashSet<String>();
                publish(company, new Session(credentials.requireToken(company, "publicar"), () -> {
                    heartbeat.run();
                    renew.run();
                }), product, delivery, warnings);
                return finish(company, productId, "PUBLISHED", List.copyOf(warnings));
            } catch (ResponseStatusException failure) {
                publications.finish(company, productId, "FAILED", failure.getReason());
                int status = failure.getStatusCode().value();
                if (notifications != null && (status == HttpStatus.BAD_GATEWAY.value()
                        || status == HttpStatus.TOO_MANY_REQUESTS.value()
                        || status == HttpStatus.SERVICE_UNAVAILABLE.value())) {
                    notifications.notifyIntegrationError(company, "LOJA_INTEGRADA", "PUBLISH_" + status,
                            failure.getReason() != null ? failure.getReason() : "Falha ao publicar produto na Loja Integrada.");
                }
                throw failure;
            }
        });
    }

    Status update(long company, long productId, Runnable heartbeat) {
        return publications.exclusively(company, renew -> {
            if (!isPublished(company, productId)) return null;
            var product = publications.product(company, productId);
            var delivery = validate(company, product);
            var session = new Session(credentials.requireToken(company, "atualizar"), () -> {
                heartbeat.run();
                renew.run();
            });
            var warnings = new LinkedHashSet<String>();
            updateLinked(company, session, product, delivery, warnings);
            return finish(company, productId, "PUBLISHED", List.copyOf(warnings));
        });
    }

    private void updateLinked(long company, Session session, Product product, Delivery delivery, LinkedHashSet<String> warnings) {
        var group = product.group();
        long local = group.id();
        var root = readLinked(company, session, local, null, delivery.sku(), delivery.simple() ? "normal" : "atributo", null);
        long parent = id(root);
        var children = new HashMap<Long, JsonNode>();
        if (!delivery.simple()) {
            var grades = root.path("grades");
            Long grade = grades.size() == 1 ? resourceId(grades.get(0).asText()) : null;
            if (grade == null) throw conflict("A grade existente exige revisão manual.");
            var options = store.gradeOptions(session, grade);
            for (var variation : delivery.variants()) {
                var child = readLinked(company, session, local, variation.product().id(), variation.sku(),
                        "atributo_opcao", parent);
                var childOptions = child.path("variacoes");
                Long option = childOptions.size() == 1 ? resourceId(childOptions.get(0).asText()) : null;
                boolean matches = false;
                for (var entry : options) {
                    if (option != null && entry.path("id").asLong() == option
                            && variation.label().equalsIgnoreCase(entry.path("nome").asText())) matches = true;
                }
                if (!matches) throw conflict("A opção de grade de " + variation.sku() + " exige revisão manual.");
                children.put(variation.product().id(), child);
            }
        }

        long category = store.category(session, group.categoryName());
        publications.category(company, group.categoryId(), category);
        var desired = store.productPayload(root).put("nome", group.name())
                .put("descricao_completa", parentDescription(product, delivery));
        var categories = root.path("categorias");
        if (categories.size() != 1 || !Objects.equals(resourceId(categories.get(0).asText()), category)) {
            desired.putArray("categorias").add("/api/v1/categoria/" + category + "/");
        }

        var urls = new LinkedHashSet<>(group.imageUrls());
        delivery.variants().forEach(item -> urls.addAll(images(item.product())));
        var gallery = publishImages(company, session, local, parent, urls, root,
                imageOwners(group.reference(), delivery), warnings);
        if (delivery.simple()) {
            Long stock = delivery.variants().isEmpty() ? null : delivery.variants().getFirst().product().stockQuantity();
            store.updatePriceAndStock(session, root, group.salePrice(), stock);
        } else {
            for (var item : delivery.variants()) {
                var variant = item.product();
                var child = children.get(variant.id());
                String name = variant.commercialName() != null ? variant.commercialName()
                        : variant.name() == null ? group.name() : variant.name();
                String description = product.editedDescription() || variant.description() == null
                        ? group.description() : variant.description();
                var payload = store.productPayload(child).put("nome", name).put("ativo", variant.active())
                        .put("descricao_completa", descriptionHtml(description) + technicalDetails(variant));
                store.updatePriceAndStock(session, child, variant.salePrice(), variant.stockQuantity());
                store.updateProduct(session, child, payload, "atualizar variação");
                var imageIds = images(variant).stream()
                        .map(gallery::get)
                        .filter(Objects::nonNull)
                        .map(image -> store.associationImageId(session, image))
                        .distinct().toList();
                try {
                    store.associateImages(session, parent, resourceId(child.path("variacoes").get(0).asText()), imageIds, true);
                } catch (ResponseStatusException failure) {
                    if (!isImageAssociationRejection(failure)) throw failure;
                    warnings.add(associationWarning(variant));
                }
            }
            for (long obsolete : publications.obsoleteVariants(company, local, children.keySet().stream().toList())) {
                var child = store.read(session, obsolete);
                if (Objects.equals(resourceId(child.path("pai").asText()), parent)) {
                    store.updateProduct(session, child, store.productPayload(child).put("ativo", false),
                            "desativar variação removida do catálogo");
                }
            }
        }
        store.updateProduct(session, root, desired, "atualizar produto");
        var seo = resolveAndPersistSeo(company, product, delivery, root);
        syncRemoteSeo(session, root, seo);
    }

    private JsonNode readLinked(long company, Session session, long product, Long variant, String sku, String type,
                                Long parent) {
        var link = publications.link(company, product, variant);
        if (link.externalId() == null) throw conflict("Sem vínculo externo para " + sku + ". Revise antes de atualizar.");
        var remote = store.read(session, link.externalId());
        if (id(remote) != link.externalId() || !sku.equalsIgnoreCase(remote.path("sku").asText())
                || !type.equals(remote.path("tipo").asText())
                || !Objects.equals(parent, resourceId(remote.path("pai").asText()))) {
            throw conflict("O vínculo de " + sku + " tem SKU, tipo ou produto pai incompatível.");
        }
        return remote;
    }

    boolean isPublished(long company, long productId) {
        var state = publications.statuses(company, List.of(productId)).get(productId);
        return state != null && state.canWithdraw();
    }

    String blockReason(long company, long productId) {
        try {
            validate(company, publications.product(company, productId));
            return null;
        } catch (ResponseStatusException error) {
            return error.getReason();
        }
    }

    public Status withdraw(long productId) {
        return withdraw(currentUser.getCurrentCompanyId(), productId, () -> {});
    }

    Status withdraw(long company, long productId, Runnable heartbeat) {
        return publications.exclusively(company, renew -> {
            publications.product(company, productId);
            var link = publications.link(company, productId, null);
            if (link.externalId() == null || !publications.wasPublished(company, productId)) {
                throw conflict("Publique este produto antes de retirar da Loja Integrada.");
            }
            publications.begin(company, productId);
            try {
                var session = new Session(credentials.requireToken(company, "retirar"), () -> {
                    heartbeat.run();
                    renew.run();
                });
                var remote = store.read(session, link.externalId());
                store.updateProduct(session, remote, store.productPayload(remote).put("ativo", false), "retirar produto");
                return finish(company, productId, "WITHDRAWN", List.of());
            } catch (ResponseStatusException failure) {
                publications.finish(company, productId, "FAILED", failure.getReason());
                int status = failure.getStatusCode().value();
                if (notifications != null && (status == HttpStatus.BAD_GATEWAY.value()
                        || status == HttpStatus.TOO_MANY_REQUESTS.value()
                        || status == HttpStatus.SERVICE_UNAVAILABLE.value())) {
                    notifications.notifyIntegrationError(company, "LOJA_INTEGRADA", "WITHDRAW_" + status,
                            failure.getReason() != null ? failure.getReason() : "Falha ao retirar produto da Loja Integrada.");
                }
                throw failure;
            }
        });
    }

    private Status finish(long company, long product, String state, List<String> warnings) {
        publications.finish(company, product, state, null);
        return new Status(state, null, "PUBLISHED".equals(state), warnings);
    }

    private Delivery validate(long company, Product product) {
        var group = product.group();
        return validate(group, catalog.variants(company, List.of(group)).stream().map(entry -> entry.variant()).toList());
    }

    static String updateBlockReason(Group group, List<Variant> variants) {
        try {
            var delivery = validate(group, variants);
            if (!delivery.simple()) {
                return delivery.variants().stream().filter(item -> !item.product().linkedOption())
                        .map(item -> "Sem vínculo externo para " + item.sku() + ". Revise antes de atualizar.")
                        .findFirst().orElse(null);
            }
            return null;
        } catch (ResponseStatusException failure) {
            return failure.getReason();
        }
    }

    static String publicationBlockReason(Group group, List<Variant> variants) {
        return publicationBlockReason(group, variants, true);
    }

    static String publicationBlockReason(Group group, List<Variant> variants, boolean requirePrice) {
        try {
            validate(group, variants, requirePrice);
            return null;
        } catch (ResponseStatusException error) {
            return error.getReason();
        }
    }

    private static Delivery validate(Group group, List<Variant> variants) {
        return validate(group, variants, true);
    }

    private static Delivery validate(Group group, List<Variant> variants, boolean requirePrice) {
        if (!group.active()) throw badRequest("Ative o produto antes de publicar.");
        if (group.categoryId() == null || !group.categoryActive()) {
            throw badRequest("Selecione uma categoria ativa para publicar o produto.");
        }
        String reference = group.reference().strip();
        if (reference.isBlank()) throw badRequest("Informe a referência comercial do produto.");
        String parentSku = normalizeSku(reference);
        boolean simple = variants.isEmpty() || (variants.size() == 1
                && (variants.getFirst().simple()
                || ("XBZ".equals(group.source()) && variants.getFirst().primaryColor() == null
                    && variants.getFirst().secondaryColor() == null
                    && variants.getFirst().size() == null)));
        var entries = simple ? List.<LojaVariationLabels.Entry>of()
                : variants.stream().map(variant -> labelEntry(group, variant)).toList();
        var labels = LojaVariationLabels.names(entries);
        var conflicts = LojaVariationLabels.duplicates(entries, labels);
        var unlinked = new HashSet<Long>();
        variants.stream().filter(variant -> !variant.linkedOption()).forEach(variant -> unlinked.add(variant.id()));
        for (var conflict : conflicts) {
            if (conflict.stream().noneMatch(entry -> unlinked.contains(entry.id()))) continue;
            var ids = conflict.stream().map(LojaVariationLabels.Entry::id).collect(java.util.stream.Collectors.toSet());
            String references = variants.stream().filter(v -> ids.contains(v.id()))
                    .map(v -> Objects.toString(v.reference(), "#" + v.id())).collect(java.util.stream.Collectors.joining(", "));
            throw badRequest("A opção " + labels.get(conflict.getFirst().id()) + " é ambígua. Edite o nome comercial de: " + references + ".");
        }
        var missing = new ArrayList<String>();
        var resolved = new ArrayList<Variation>();
        var references = new HashSet<String>();
        references.add(parentSku.toLowerCase(Locale.ROOT));
        validateImages(group.imageUrls());
        for (var variant : variants) {
            String variantReference = variant.reference() == null ? "" : variant.reference().strip();
            if (variantReference.isEmpty() || (variantReference.equalsIgnoreCase(reference) && !simple)) {
                variantReference = reference + "-" + variant.id();
            }
            String sku = simple ? parentSku : normalizeSku(variantReference);
            if (!simple && !references.add(sku.toLowerCase(Locale.ROOT))) {
                throw badRequest("As referências geram o mesmo SKU na Loja Integrada: " + sku + ".");
            }
            if (requirePrice && (variant.salePrice() == null || variant.salePrice().signum() < 0)) missing.add(variantReference);
            validateImages(images(variant));
            resolved.add(new Variation(variant, sku, labels.get(variant.id())));
        }
        if (!missing.isEmpty()) throw badRequest("Informe o preço de venda para: " + String.join(", ", missing));
        if (requirePrice && (group.salePrice() == null || group.salePrice().signum() < 0)) {
            throw badRequest("Informe o preço de venda do produto.");
        }
        return new Delivery(parentSku, simple, resolved);
    }

    static String normalizeSku(String reference) {
        if (VALID_SKU.matcher(reference).matches()) return reference;
        String ascii = ACCENTS.matcher(Normalizer.normalize(reference, Normalizer.Form.NFD)).replaceAll("");
        var invalid = INVALID_SKU_CHARACTERS.matcher(ascii);
        if (ascii.isEmpty() || invalid.matches()) {
            throw badRequest("A referência " + reference + " não pode gerar um SKU válido na Loja Integrada.");
        }
        return invalid.replaceAll("-");
    }

    private void publish(long company, Session session, Product product, Delivery delivery, LinkedHashSet<String> warnings) {
        var group = product.group();
        long local = group.id();
        String type = delivery.simple() ? "normal" : "atributo";
        var existing = resolve(company, session, local, null, product.importedId(), delivery.sku(), type, null);
        var existingVariants = new HashMap<Long, JsonNode>();
        if (!delivery.simple()) {
            Long parent = existing == null ? null : id(existing);
            for (var variation : delivery.variants()) {
                var variant = variation.product();
                existingVariants.put(variant.id(), resolve(company, session, local, variant.id(),
                        imported(company, product, variant), variation.sku(), "atributo_opcao", parent));
            }
        }

        Long grade = null;
        if (!delivery.simple()) {
            if (existingVariants.values().stream().anyMatch(Objects::isNull)) {
                if (existing == null) {
                    grade = store.colorGrade(session);
                } else {
                    var grades = existing.path("grades");
                    if (!grades.isArray() || grades.size() != 1 || (grade = resourceId(grades.get(0).asText())) == null) {
                        throw conflict("O produto pai existente precisa ter uma única grade válida para adicionar novas variações.");
                    }
                }
            }
        }
        var seo = resolveAndPersistSeo(company, product, delivery, existing);
        long category = store.category(session, group.categoryName());
        publications.category(company, group.categoryId(), category);
        var root = store.productPayload(existing)
                .put("sku", delivery.sku()).put("nome", group.name()).put("tipo", type);
        root.put("descricao_completa", parentDescription(product, delivery));
        root.putArray("categorias").add("/api/v1/categoria/" + category + "/");
        if (existing == null && seo.seoSlug() != null && !seo.seoSlug().isBlank()) {
            root.put("apelido", seo.seoSlug());
        }
        if (grade != null && existing == null) {
            root.putArray("grades").add("/api/v1/grades/" + grade);
        }
        long external = existing == null
                ? create(company, session, local, null, delivery.sku(), root)
                : id(existing);
        publications.link(company, local, null, external, null);
        JsonNode remoteParent = existing;
        if (existing == null) {
            remoteParent = store.read(session, external);
            String remoteApelido = ProductSeoService.normalizeExistingSlug(remoteParent.path("apelido").asText(""));
            if (remoteApelido != null) {
                publications.preservePublishedSlug(company, local, remoteApelido);
            }
            root = store.productPayload(remoteParent).setAll(root);
            if (remoteParent.hasNonNull("apelido") && !remoteParent.path("apelido").asText("").isBlank()) {
                root.put("apelido", remoteParent.path("apelido").asText());
            }
        }

        var parentImages = new LinkedHashSet<>(group.imageUrls());
        delivery.variants().forEach(variant -> parentImages.addAll(images(variant.product())));
        var gallery = publishImages(company, session, local, external, parentImages, existing,
                imageOwners(group.reference(), delivery), warnings);
        if (delivery.simple()) {
            store.price(session, external, product.group().salePrice());
            if (!delivery.variants().isEmpty()) {
                var variant = delivery.variants().getFirst().product();
                store.stock(session, external, variant.stockQuantity());
                publications.link(company, local, variant.id(), external, null);
            }
        } else {
            var parentImageIds = new HashMap<String, Long>();
            for (var variation : delivery.variants()) {
                for (String url : images(variation.product())) {
                    var image = gallery.get(url);
                    if (image != null) {
                        parentImageIds.computeIfAbsent(url, key -> store.associationImageId(session, image));
                    }
                }
            }
            for (var variant : delivery.variants()) {
                publishVariant(company, session, product, external, grade, variant,
                        existingVariants.get(variant.product().id()), parentImageIds, warnings);
            }
            var current = delivery.variants().stream().map(variant -> variant.product().id()).toList();
            for (long obsolete : publications.obsoleteVariants(company, local, current)) {
                var remote = store.read(session, obsolete);
                if (Objects.equals(resourceId(remote.path("pai").asText("")), external) && remote.path("ativo").asBoolean()) {
                    store.put(session, PRODUCTS + "/" + obsolete, store.productPayload(remote).put("ativo", false),
                            "desativar variação removida do catálogo");
                }
            }
        }
        store.put(session, PRODUCTS + "/" + external, root.put("ativo", true).put("removido", false), "ativar produto");
        syncRemoteSeo(session, remoteParent, seo);
    }

    private ProductSeoService.Generated resolveAndPersistSeo(long company, Product product, Delivery delivery, JsonNode existingRemote) {
        var group = product.group();
        long local = group.id();
        var current = publications.readSeo(company, local);
        List<String> colors = delivery.variants().stream()
                .map(item -> item.product().primaryColor())
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .toList();
        List<String> sizes = delivery.variants().stream()
                .map(item -> item.product().size())
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .limit(4)
                .toList();
        String characteristics = sizes.isEmpty() ? null : "Tamanhos: " + String.join(", ", sizes);
        var generated = seoService.generate(new ProductSeoService.Input(
                group.reference(),
                group.name(),
                group.description(),
                group.categoryName(),
                colors,
                characteristics
        ));
        boolean alreadyPublished = existingRemote != null;
        if (alreadyPublished) {
            String remoteApelido = ProductSeoService.normalizeExistingSlug(existingRemote.path("apelido").asText(""));
            if (remoteApelido != null) {
                publications.preservePublishedSlug(company, local, remoteApelido);
            }
        }
        publications.saveMissingSeo(company, local, generated.seoTitle(), generated.seoDescription(),
                generated.seoSlug(), !alreadyPublished);
        String finalTitle = current.title() != null ? current.title() : generated.seoTitle();
        String finalDescription = current.description() != null ? current.description() : generated.seoDescription();
        String finalSlug = alreadyPublished
                ? (ProductSeoService.normalizeExistingSlug(existingRemote.path("apelido").asText("")) != null
                        ? ProductSeoService.normalizeExistingSlug(existingRemote.path("apelido").asText(""))
                        : current.slug())
                : (current.slug() != null ? current.slug() : generated.seoSlug());
        return new ProductSeoService.Generated(finalTitle, finalDescription, finalSlug);
    }

    private void syncRemoteSeo(Session session, JsonNode remoteParent, ProductSeoService.Generated seo) {
        if (remoteParent == null || seo == null) {
            return;
        }
        Long seoId = resourceId(remoteParent.path("seo").asText(""));
        if (seoId != null) {
            store.syncSeo(session, seoId, seo.seoTitle(), seo.seoDescription());
        }
    }

    private void publishVariant(long company, Session session, Product product, long parent, Long grade, Variation item,
                                JsonNode previous, Map<String, Long> parentImageIds, LinkedHashSet<String> warnings) {
        long local = product.group().id();
        var variant = item.product();
        String name = variant.commercialName() != null ? variant.commercialName()
                : variant.name() == null ? product.group().name() : variant.name();
        String description = product.editedDescription() || variant.description() == null
                ? product.group().description() : variant.description();
        var imageIds = images(variant).stream().map(parentImageIds::get).filter(Objects::nonNull).distinct().toList();
        String label = item.label();
        var payload = store.productPayload(previous)
                .put("sku", item.sku()).put("nome", name)
                .put("tipo", "atributo_opcao").put("pai", uri(parent));
        payload.put("descricao_completa", descriptionHtml(description) + technicalDetails(variant));
        if (previous == null) {
            if (grade == null) throw conflict("A grade da nova variação não está disponível.");
            payload.putArray("variacoes").add(store.option(session, grade, label));
        }
        String content = mapper.valueToTree(List.of(parent, name, item, imageIds, payload.path("variacoes"),
                Objects.toString(description, ""))).toString();
        String fingerprint = UUID.nameUUIDFromBytes(content.getBytes(StandardCharsets.UTF_8)).toString();
        if (publications.variantCompleted(company, local, variant.id(), fingerprint)) return;
        publications.completeVariant(company, local, variant.id(), null);
        long external = previous == null
                ? create(company, session, local, variant.id(), item.sku(), payload) : id(previous);
        publications.link(company, local, variant.id(), external, null);
        if (previous == null) payload = store.productPayload(store.read(session, external)).setAll(payload);
        store.price(session, external, variant.salePrice());
        store.stock(session, external, variant.stockQuantity());
        store.put(session, PRODUCTS + "/" + external, payload.put("ativo", variant.active()).put("removido", false),
                "atualizar variação");
        boolean associationFailed = false;
        if (!imageIds.isEmpty()) {
            var options = payload.path("variacoes");
            if (!options.isArray() || options.isEmpty()) {
                throw conflict("A variação " + item.sku() + " não possui opção de grade para associar as imagens.");
            }
            for (var option : options) {
                Long optionId = resourceId(option.asText());
                if (optionId == null) throw conflict("A Loja Integrada devolveu uma opção de grade inválida.");
                try {
                    store.associateImages(session, parent, optionId, imageIds);
                } catch (ResponseStatusException failure) {
                    if (!isImageAssociationRejection(failure)) throw failure;
                    associationFailed = true;
                    warnings.add(associationWarning(variant));
                }
            }
        }
        if (!associationFailed) {
            publications.completeVariant(company, local, variant.id(), fingerprint);
        }
    }

    private JsonNode resolve(long company, Session session, long product, Long variant, Long imported,
                             String sku, String type, Long parent) {
        var link = publications.link(company, product, variant);
        Long known = link.externalId() != null ? link.externalId() : imported;
        JsonNode remote;
        if (known != null) {
            remote = store.readIfPresent(session, known);
            if (remote == null) {
                if (variant == null) {
                    publications.clearLinks(company, product);
                } else {
                    publications.clearVariantLink(company, product, variant);
                }
                if (store.findSku(session, sku) != null) throw skuConflict(sku);
                return null;
            }
            if (id(remote) != known) throw conflict("A Loja Integrada devolveu um vínculo diferente do esperado.");
        } else {
            String lookup = link.pendingSku() == null ? sku : link.pendingSku();
            remote = store.findSku(session, lookup);
            if (remote != null && link.pendingSku() == null) throw skuConflict(sku);
            if (remote == null && !lookup.equalsIgnoreCase(sku)) {
                throw conflict("Restaure a referência " + lookup + " para reconciliar a tentativa anterior.");
            }
            if (remote != null) remote = store.read(session, id(remote));
        }
        if (remote != null) {
            if (!sku.equalsIgnoreCase(remote.path("sku").asText())) {
                var collision = store.findSku(session, sku);
                if (collision != null && id(collision) != id(remote)) throw skuConflict(sku);
            }
            if (!type.equals(remote.path("tipo").asText())
                    || (variant != null && parent == null)
                    || !Objects.equals(parent, resourceId(remote.path("pai").asText("")))
                    || remote.path("removido").asBoolean()) {
                throw conflict("O registro externo não corresponde ao tipo ou vínculo esperado para " + sku + ".");
            }
            publications.link(company, product, variant, id(remote), null);
        }
        return remote;
    }

    private long create(long company, Session session, long product, Long variant, String sku, ObjectNode payload) {
        var previous = publications.link(company, product, variant);
        publications.link(company, product, variant, null, sku);
        try {
            long external = id(store.post(session, PRODUCTS, payload.put("ativo", false).put("removido", false),
                    variant == null ? "criar produto" : "criar variação"));
            publications.link(company, product, variant, external, null);
            return external;
        } catch (ResponseStatusException failure) {
            // Explicit rejection does not leave a newly attempted creation pending.
            if (previous.pendingSku() == null && failure.getStatusCode().is4xxClientError()) {
                publications.link(company, product, variant, null, null);
            }
            throw failure;
        }
    }

    private Map<String, String> imageOwners(String groupReference, Delivery delivery) {
        var owners = new HashMap<String, String>();
        for (var variation : delivery.variants()) {
            String ref = variation.product().reference() != null ? variation.product().reference() : groupReference;
            for (String url : images(variation.product())) {
                owners.putIfAbsent(url, ref);
            }
        }
        return owners;
    }

    private Map<String, JsonNode> publishImages(long company, Session session, long product, long external,
                                            java.util.Collection<String> urls, JsonNode existing,
                                            Map<String, String> owners, LinkedHashSet<String> warnings) {
        var gallery = new HashMap<String, JsonNode>();
        List<JsonNode> remote = null;
        int nextPosition = publications.imagePosition(company, product, external);
        for (String url : new LinkedHashSet<>(urls)) {
            if (remote == null) {
                remote = store.images(session, external);
                nextPosition = Math.max(nextPosition, remote.stream().mapToInt(node -> node.path("posicao").asInt(-1))
                        .max().orElse(-1) + 1);
                if (!remote.isEmpty()) nextPosition = Math.max(1, nextPosition);
            }
            var state = publications.image(company, product, external, url);
            if (state != null && state.externalId() != null) {
                var linked = remote.stream().filter(image -> id(image) == state.externalId()).findFirst();
                if (linked.isPresent()) {
                    gallery.put(url, linked.get());
                    continue;
                }
            }
            boolean pending = state != null && state.externalId() == null;
            int position = pending ? state.position() : nextPosition++;
            var matching = remote.stream().filter(image -> hasImageUrl(image, url)
                    || (pending && image.path("posicao").asInt(-1) == position
                        && (!image.hasNonNull("imagem_url") || url.equals(image.path("imagem_url").asText())))).toList();
            if (matching.size() > 1) throw conflict("Há mais de uma imagem correspondente na loja.");
            if (!matching.isEmpty()) {
                long image = id(matching.getFirst());
                publications.image(company, product, external, url, position, image);
                gallery.put(url, matching.getFirst());
                continue;
            }
            JsonNode existingImage = existing == null ? null : existingImage(existing.path("imagens"), url);
            if (existingImage != null) {
                gallery.put(url, existingImage);
                continue;
            }
            if (pending && remote.stream().anyMatch(image -> (image.path("posicao").asInt(-1) < 0 || image.path("posicao").asInt(-1) == position))) {
                throw conflict("Não foi possível confirmar a imagem enviada anteriormente.");
            }
            publications.image(company, product, external, url, position, null);
            try {
                var image = store.upload(session, external, url, position);
                publications.image(company, product, external, url, position, id(image));
                gallery.put(url, image);
            } catch (ResponseStatusException failure) {
                if (isImageRejection(failure)) {
                    String ownerRef = owners.getOrDefault(url, String.valueOf(product));
                    warnings.add("Imagem rejeitada (" + ownerRef + "): " + url);
                    continue;
                }
                throw failure;
            } catch (IllegalArgumentException failure) {
                String ownerRef = owners.getOrDefault(url, String.valueOf(product));
                warnings.add("Imagem inválida (" + ownerRef + "): " + url);
            }
        }
        return gallery;
    }

    private static String associationWarning(Variant variant) {
        return "Não foi possível associar as imagens à opção de grade da variação " + variant.reference() + ".";
    }

    private static boolean isImageAssociationRejection(ResponseStatusException failure) {
        return failure.getStatusCode().value() == 409
                && failure.getReason() != null
                && failure.getReason().contains("associar imagens à opção de grade");
    }

    private static boolean isImageRejection(ResponseStatusException failure) {
        return failure.getStatusCode().value() == 409
                && failure.getReason() != null
                && failure.getReason().contains("enviar imagem");
    }

    private static JsonNode existingImage(JsonNode images, String url) {
        for (var image : images) {
            if (hasImageUrl(image, url)) return image;
        }
        return null;
    }

    private static boolean hasImageUrl(JsonNode image, String url) {
        return List.of("grande", "media", "pequena", "imagem_url").stream()
                .anyMatch(field -> url.equals(image.path(field).asText()));
    }

    private Long imported(long company, Product product, Variant variant) {
        return product.importedId() == null ? null : publications.importedVariant(company, variant.id());
    }

    private static LojaVariationLabels.Entry labelEntry(Group group, Variant variant) {
        String sourceReference = variant.sourceReference();
        String suffix = null;
        if ("XBZ".equals(group.source()) && variant.externalCode() != null && sourceReference != null) {
            int separator = sourceReference.lastIndexOf('-');
            if (separator >= 0) suffix = sourceReference.substring(separator + 1);
        }
        return new LojaVariationLabels.Entry(variant.id(), variant.primaryColor(), variant.secondaryColor(),
                variant.size(), suffix, variant.commercialName(), variant.name(), variant.description(),
                variant.supplierImage(), variant.height(), variant.width(), variant.depth());
    }

    private static String parentDescription(Product product, Delivery delivery) {
        var representative = delivery.variants().stream().map(Variation::product)
                .filter(variant -> variant.weightGrams() != null && variant.weightGrams().signum() > 0)
                .findFirst();
        String details = representative.map(LojaIntegradaPublicationService::technicalDetails)
                .orElseGet(() -> delivery.variants().stream().map(Variation::product)
                        .map(LojaIntegradaPublicationService::technicalDetails).filter(value -> !value.isEmpty())
                        .findFirst().orElse(""));
        return descriptionHtml(product.group().description()) + details + QUOTE_NOTICES;
    }

    private static String technicalDetails(Variant variant) {
        var fields = new java.util.ArrayList<String>();
        appendMeasurement(fields, "Altura", variant.height(), "cm");
        appendMeasurement(fields, "Largura", variant.width(), "cm");
        appendMeasurement(fields, "Profundidade", variant.depth(), "cm");
        appendMeasurement(fields, "Peso aproximado", variant.weightGrams(), "g");
        return fields.isEmpty() ? "" : "<p>" + String.join("<br>", fields) + "</p>";
    }

    private static void appendMeasurement(List<String> fields, String label, BigDecimal value, String unit) {
        if (value != null && value.signum() > 0) {
            fields.add(label + ": " + value.stripTrailingZeros().toPlainString().replace('.', ',') + " " + unit);
        }
    }

    private static String descriptionHtml(String description) {
        if (description == null || description.isEmpty()) return "";
        return "<p>" + HtmlUtils.htmlEscape(description, StandardCharsets.UTF_8.name())
                .replace("\r\n", "\n").replace("\n", "<br>") + "</p>";
    }

    private static List<String> images(Variant variant) {
        if (variant.imageUrls() != null && !variant.imageUrls().isEmpty()) return variant.imageUrls();
        return variant.imageUrl() == null ? List.of() : List.of(variant.imageUrl());
    }

    private static void validateImages(List<String> images) {
        if (images == null) return;
        for (String image : images) {
            try {
                var url = URI.create(image);
                if ("https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null && url.getUserInfo() == null) continue;
            } catch (IllegalArgumentException ignored) {
                // Return the same validation response for malformed and unsupported URLs.
            }
            throw badRequest("Revise as imagens do produto. Informe URLs HTTPS válidas.");
        }
    }

    private static ResponseStatusException skuConflict(String sku) {
        return conflict("A referência " + sku + " já pertence a outro registro na Loja Integrada.");
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
