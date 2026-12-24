package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository;
import br.com.rafael.brindesmanager.security.CatalogAccessResolver;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ProductEditorService {
    private static final TypeReference<List<String>> URLS = new TypeReference<>() {};

    public record Request(@NotBlank @Size(max = 150) String reference, @NotBlank @Size(max = 250) String name,
                          @Size(max = 16000) String description, Long categoryId, Long supplierId, @Size(max = 100) String newCategoryName,
                          @DecimalMin("0.00") @Digits(integer = 16, fraction = 2) BigDecimal salePrice,
                          @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal sourcePrice,
                          @NotNull @Size(max = 30) List<String> imageUrls,
                          Long simpleVariantId, @PositiveOrZero Long simpleStock, String revision,
                          @NotNull @Size(max = 25000) List<@NotNull @Valid VariantRequest> variants,
                          @Size(max = 70) String seoTitle,
                          @Size(max = 320) String seoDescription,
                          @Size(max = 200) String seoSlug,
                          Boolean seoTitleCustom,
                          Boolean seoDescriptionCustom,
                          Boolean seoSlugCustom,
                          String editTarget) {
        public Request(String reference, String name, String description, Long categoryId, Long supplierId, String newCategoryName,
                       BigDecimal salePrice, BigDecimal sourcePrice, List<String> imageUrls, Long simpleVariantId,
                       Long simpleStock, String revision, List<VariantRequest> variants,
                       String seoTitle, String seoDescription, String seoSlug,
                       Boolean seoTitleCustom, Boolean seoDescriptionCustom, Boolean seoSlugCustom) {
            this(reference, name, description, categoryId, supplierId, newCategoryName, salePrice, sourcePrice, imageUrls,
                    simpleVariantId, simpleStock, revision, variants, seoTitle, seoDescription, seoSlug,
                    seoTitleCustom, seoDescriptionCustom, seoSlugCustom, null);
        }

        public Request(String reference, String name, String description, Long categoryId, Long supplierId, String newCategoryName,
                       BigDecimal salePrice, BigDecimal sourcePrice, List<String> imageUrls, Long simpleVariantId,
                       Long simpleStock, String revision, List<VariantRequest> variants) {
            this(reference, name, description, categoryId, supplierId, newCategoryName, salePrice, sourcePrice, imageUrls,
                    simpleVariantId, simpleStock, revision, variants, null, null, null, null, null, null, null);
        }
    }

    public record SeoSuggestRequest(Long productId, @Size(max = 150) String reference, @Size(max = 250) String name,
                                    @Size(max = 16000) String description, Long categoryId, @Size(max = 100) String newCategoryName,
                                    List<String> colors) {}

    public record VariantRequest(Long id, @Size(max = 150) String reference, @Size(max = 100) String color,
                                 @Size(max = 100) String size, @PositiveOrZero Long stock,
                                 @NotNull @Size(max = 30) List<String> imageUrls, @Size(max = 100) String commercialName) {}

    public record Variant(long id, String reference, String color, String size, Long stock, BigDecimal sourcePrice,
                          boolean integrated, List<String> imageUrls, String commercialName) {}

    public record Product(long id, String source, String reference, String name, String description, Long categoryId, Long supplierId,
                          BigDecimal salePrice, BigDecimal sourcePrice, BigDecimal markupPercent,
                          List<String> imageUrls, Variant simpleVariant, List<Variant> variants,
                          String revision,
                          String seoTitle, String seoDescription, String seoSlug,
                          boolean seoTitleCustom, boolean seoDescriptionCustom, boolean seoSlugCustom,
                          boolean seoSlugLocked,
                          String sharingScope, boolean shared, boolean canEditCore) {
        public Product(long id, String source, String reference, String name, String description, Long categoryId, Long supplierId,
                       BigDecimal salePrice, BigDecimal sourcePrice, BigDecimal markupPercent,
                       List<String> imageUrls, Variant simpleVariant, List<Variant> variants,
                       String revision,
                       String seoTitle, String seoDescription, String seoSlug,
                       boolean seoTitleCustom, boolean seoDescriptionCustom, boolean seoSlugCustom,
                       boolean seoSlugLocked) {
            this(id, source, reference, name, description, categoryId, supplierId, salePrice, sourcePrice, markupPercent,
                    imageUrls, simpleVariant, variants, revision, seoTitle, seoDescription, seoSlug,
                    seoTitleCustom, seoDescriptionCustom, seoSlugCustom, seoSlugLocked, "EXCLUSIVE", false, true);
        }
    }

    private record Row(long id, String source, String reference, String name, String description, Long categoryId, Long supplierId,
                       BigDecimal salePrice, String imageUrls, String updatedAt,
                       String seoTitle, String seoDescription, String seoSlug,
                       boolean seoTitleCustom, boolean seoDescriptionCustom, boolean seoSlugCustom,
                       boolean seoSlugLocked, String sharingScope, Long ownerCompanyId) {}
    private record Option(Variant variant, boolean simple) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final CurrentUserService currentUser;
    private final CatalogAccessResolver accessResolver;
    private final CategoryService categories;
    private final ManualProductService manualProducts;
    private final CatalogPricingService pricing;
    private final SupplierService suppliers;
    private final ProductSeoService seoService;
    private final ImageStorageService imageStorageService;

    @Transactional(readOnly = true)
    public ProductSeoService.Generated suggestSeo(SeoSuggestRequest request) {
        long company = currentUser.getCurrentCompanyId();
        String categoryName = clean(request.newCategoryName());
        if (categoryName == null && request.categoryId() != null) {
            categoryName = categoryName(company, request.categoryId());
        }
        return seoService.generate(new ProductSeoService.Input(
                request.reference(),
                request.name(),
                request.description(),
                categoryName,
                request.colors(),
                null
        ));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Product read(long id) {
        return read(currentUser.getCurrentCompanyId(), id);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Product readForCompany(Long requestedCompanyId, long id) {
        return read(accessResolver.resolveCompanyId(requestedCompanyId), id);
    }

    @Transactional
    public Product create(Request request) {
        if (request.simpleVariantId() != null || request.variants().stream().anyMatch(v -> v.id() != null)) {
            throw new BusinessException("Um novo produto aceita apenas novas variações");
        }
        requireManualFields(request);
        if (request.categoryId() != null && clean(request.newCategoryName()) != null) {
            throw new BusinessException("Selecione uma categoria ou informe um nome novo");
        }
        long company = currentUser.getCurrentCompanyId();
        pricing.lockCompany(company);
        String newCategory = clean(request.newCategoryName());
        var created = manualProducts.create(new CreateProductRequest(request.reference().strip(), request.name().strip(),
                request.description(), request.salePrice(), request.supplierId(), request.categoryId(), newCategory));
        long id = jdbc.queryForObject("select product_id from catalog_variants where id = ?", Long.class, created.id());
        return save(company, id, new Request(request.reference(), request.name(), request.description(),
                created.categoryId(), request.supplierId(), null, request.salePrice(), request.sourcePrice(), request.imageUrls(),
                request.variants().isEmpty() ? created.id() : null, request.simpleStock(), null, request.variants(),
                request.seoTitle(), request.seoDescription(), request.seoSlug(),
                request.seoTitleCustom(), request.seoDescriptionCustom(), request.seoSlugCustom()), true);
    }

    @Transactional
    public Product update(long id, Request request) {
        return save(currentUser.getCurrentCompanyId(), id, request, false);
    }

    @Transactional
    public Product updateForCompany(Long requestedCompanyId, long id, Request request) {
        return save(accessResolver.resolveCompanyId(requestedCompanyId), id, request, false);
    }

    private Product save(long company, long id, Request request, boolean creating) {
        pricing.lockCompany(company);
        Row current = product(company, id, true);
        var existing = options(company, id, current.reference());
        if (!creating && !revision(current, existing).equals(request.revision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "O produto mudou. Recarregue o formulário antes de salvar.");
        }
        boolean manual = "MANUAL".equals(current.source());
        boolean shared = "SHARED".equals(current.sharingScope());
        boolean coreEditRequested = "CORE".equalsIgnoreCase(clean(request.editTarget()));
        if (shared && coreEditRequested) {
            accessResolver.requireSuperAdmin();
        }
        boolean updateExclusiveBase = manual && !shared && Objects.equals(current.ownerCompanyId(), company);
        if (manual) {
            requireManualFields(request);
        }
        long supplier = manual ? suppliers.requireActiveSupplier(company, request.supplierId()) : current.supplierId();
        Long categoryId = resolveCategory(company, request, current.categoryId());
        String reference = request.reference().strip();
        String name = request.name().strip();
        String gallery = encodeUrls(request.imageUrls());
        if (updateExclusiveBase) {
            try {
                jdbc.update("""
                        update catalog_products set reference = ?, name = ?, description = ?, category_id = ?, updated_at = now()
                        where id = ? and owner_company_id = ?
                        """, reference, name, request.description(), categoryId, id, company);
            } catch (DuplicateKeyException conflict) {
                throw new ProductReferenceConflictException(reference);
            }
        } else if (shared && coreEditRequested) {
            jdbc.update("""
                    update catalog_products
                    set shared_name = ?, shared_description = ?, image_urls = cast(? as jsonb), updated_at = now()
                    where id = ?
                    """, name, request.description(), gallery, id);
            if (request.imageUrls() != null && !request.imageUrls().isEmpty()) {
                imageStorageService.markUrlsAsShared(request.imageUrls());
            }
        }
        String categoryName = categoryName(company, categoryId);
        List<String> variantColors = request.variants().stream()
                .map(VariantRequest::color)
                .map(this::clean)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        List<String> variantSizes = request.variants().stream()
                .map(VariantRequest::size)
                .map(this::clean)
                .filter(Objects::nonNull)
                .distinct()
                .limit(4)
                .toList();
        String characteristics = variantSizes.isEmpty() ? null : "Tamanhos: " + String.join(", ", variantSizes);
        var generatedSeo = seoService.generate(new ProductSeoService.Input(
                reference, name, request.description(), categoryName, variantColors, characteristics));

        String requestedTitle = seoService.validateTitle(request.seoTitle());
        String requestedDescription = seoService.validateDescription(request.seoDescription());
        String requestedSlug = current.seoSlugLocked() ? current.seoSlug() : seoService.validateSlug(request.seoSlug());

        boolean titleCustom;
        String finalSeoTitle;
        if (requestedTitle != null) {
            finalSeoTitle = requestedTitle;
            titleCustom = request.seoTitleCustom() != null
                    ? request.seoTitleCustom()
                    : (current.seoTitleCustom() || !Objects.equals(requestedTitle, generatedSeo.seoTitle()));
        } else if (!creating && current.seoTitleCustom() && current.seoTitle() != null) {
            finalSeoTitle = current.seoTitle();
            titleCustom = true;
        } else {
            finalSeoTitle = generatedSeo.seoTitle();
            titleCustom = false;
        }

        boolean descriptionCustom;
        String finalSeoDescription;
        if (requestedDescription != null) {
            finalSeoDescription = requestedDescription;
            descriptionCustom = request.seoDescriptionCustom() != null
                    ? request.seoDescriptionCustom()
                    : (current.seoDescriptionCustom() || !Objects.equals(requestedDescription, generatedSeo.seoDescription()));
        } else if (!creating && current.seoDescriptionCustom() && current.seoDescription() != null) {
            finalSeoDescription = current.seoDescription();
            descriptionCustom = true;
        } else {
            finalSeoDescription = generatedSeo.seoDescription();
            descriptionCustom = false;
        }

        boolean slugCustom;
        String finalSeoSlug;
        if (current.seoSlugLocked()) {
            finalSeoSlug = current.seoSlug();
            slugCustom = current.seoSlugCustom();
        } else if (requestedSlug != null) {
            finalSeoSlug = requestedSlug;
            slugCustom = request.seoSlugCustom() != null
                    ? request.seoSlugCustom()
                    : (current.seoSlugCustom() || !Objects.equals(requestedSlug, generatedSeo.seoSlug()));
        } else if (!creating && current.seoSlugCustom() && current.seoSlug() != null) {
            finalSeoSlug = current.seoSlug();
            slugCustom = true;
        } else {
            finalSeoSlug = generatedSeo.seoSlug();
            slugCustom = false;
        }

        boolean clearLocalDisplay = updateExclusiveBase || (shared && coreEditRequested);
        boolean writeLocalGallery = !(shared && coreEditRequested);
        jdbc.update("""
                update catalog_company_products
                set supplier_id = ?,
                    display_reference = ?,
                    display_name = ?,
                    display_description = case when ? then null when ? then ? else display_description end,
                    category_id = ?,
                    category_overridden = case when category_id is distinct from ? then true else category_overridden end,
                    sale_price = ?,
                    markup_percent = case when sale_price is distinct from ? then null else markup_percent end,
                    image_urls = case when ? then cast(? as jsonb) else image_urls end,
                    seo_title = ?, seo_description = ?, seo_slug = ?,
                    seo_title_custom = ?, seo_description_custom = ?, seo_slug_custom = ?,
                    updated_at = now()
                where company_id = ? and product_id = ?
                """, supplier, clearLocalDisplay ? null : reference, clearLocalDisplay ? null : name, clearLocalDisplay,
                !Objects.equals(Objects.toString(current.description(), ""), Objects.toString(request.description(), "")),
                Objects.toString(request.description(), ""),
                categoryId, categoryId, request.salePrice(), request.salePrice(),
                writeLocalGallery, gallery,
                finalSeoTitle, finalSeoDescription, finalSeoSlug,
                titleCustom, descriptionCustom, slugCustom,
                company, id);

        Map<Long, Option> byId = existing.stream()
                .collect(Collectors.toMap(option -> option.variant().id(), Function.identity()));
        var keep = new HashSet<Long>();
        var requestedReferences = new HashSet<String>();
        if (request.variants().isEmpty()) {
            Option simple = request.simpleVariantId() == null
                    ? existing.stream().filter(Option::simple).findFirst().orElse(null)
                    : requireOption(request.simpleVariantId(), byId);
            long variantId = simple == null ? addOption(company, id) : simple.variant().id();
            keep.add(variantId);
            if (simple != null && simple.variant().integrated()) {
                jdbc.update("update catalog_company_variants set simple = true where company_id = ? and variant_id = ?",
                        company, variantId);
            } else {
                editOption(company, variantId, true, false, null, null, null, request.simpleStock(), "[]", null);
            }
        } else {
            for (VariantRequest variant : request.variants()) {
                String variantReference = clean(variant.reference());
                if (variantReference != null && !requestedReferences.add(variantReference.toLowerCase(Locale.ROOT))) {
                    throw new BusinessException("Informe referências diferentes para as variações do produto");
                }
                Option option = variant.id() == null ? null : requireOption(variant.id(), byId);
                long variantId = option == null ? addOption(company, id) : option.variant().id();
                if (!keep.add(variantId)) {
                    throw new BusinessException("Uma variação foi informada mais de uma vez");
                }
                editOption(company, variantId, false, option != null && option.variant().integrated(), variantReference,
                        clean(variant.color()), clean(variant.size()), variant.stock(), encodeUrls(variant.imageUrls()),
                        clean(variant.commercialName()));
            }
        }
        for (Option option : existing) {
            if (!keep.contains(option.variant().id())) {
                jdbc.update("update catalog_company_variants set hidden = true where company_id = ? and variant_id = ?",
                        company, option.variant().id());
            }
        }
        if (manual) {
            jdbc.update("""
                    update catalog_company_variants cv set source_price = ?
                    from catalog_variants v
                    where cv.company_id = ? and cv.variant_id = v.id and v.product_id = ?
                      and v.external_code is null and not cv.hidden
                    """, request.sourcePrice(), company, id);
        }

        if (!creating) {
            var removedUrls = new HashSet<String>(decodeUrls(current.imageUrls(), null));
            for (Option option : existing) {
                if (option.variant().imageUrls() != null) {
                    removedUrls.addAll(option.variant().imageUrls());
                }
            }
            if (request.imageUrls() != null) {
                request.imageUrls().forEach(removedUrls::remove);
            }
            for (VariantRequest variant : request.variants()) {
                if (variant.imageUrls() != null) {
                    variant.imageUrls().forEach(removedUrls::remove);
                }
            }
            if (!removedUrls.isEmpty()) {
                imageStorageService.scheduleCleanupAfterCommit(company, removedUrls);
            }
        }
        return read(company, id);
    }

    private void requireManualFields(Request request) {
        if (request.categoryId() == null && clean(request.newCategoryName()) == null) {
            throw new BusinessException("Selecione uma categoria para o produto");
        }
        if (request.salePrice() == null) {
            throw new BusinessException("Informe o preço de venda do produto");
        }
    }

    private Long resolveCategory(long company, Request request, Long current) {
        String name = clean(request.newCategoryName());
        if (name != null) {
            if (request.categoryId() != null) {
                throw new BusinessException("Selecione uma categoria ou informe um nome novo");
            }
            return categories.createForProductInCompany(company, name).getId();
        }
        Long id = request.categoryId();
        if (id != null && !id.equals(current)) {
            categories.lockActiveCategoryInCompany(company, id);
        }
        return id;
    }

    private Option requireOption(Long id, Map<Long, Option> options) {
        Option option = options.get(id);
        if (option == null) {
            throw new NotFoundException("Variação não encontrada neste produto");
        }
        return option;
    }

    private long addOption(long company, long product) {
        long id = jdbc.queryForObject("""
                insert into catalog_variants (product_id, owner_company_id, reference)
                values (?, ?, ?) returning id
                """, Long.class, product, company, UUID.randomUUID().toString());
        jdbc.update("""
                insert into catalog_company_variants (company_id, variant_id, confirmation_status)
                values (?, ?, 'PRESENT')
                """, company, id);
        return id;
    }

    private void editOption(long company, long id, boolean simple, boolean integrated, String reference,
                            String color, String size, Long stock, String urls, String commercialName) {
        jdbc.update("""
                update catalog_company_variants
                set simple = ?, edited = true, display_reference = ?, color = ?, size = ?,
                    image_urls = cast(? as jsonb), commercial_name = ?,
                    source_stock = case when ? then source_stock else ? end,
                    stock_reported_in_latest = case when ? then stock_reported_in_latest else ? end
                where company_id = ? and variant_id = ?
                """, simple, reference, color, size, urls, commercialName, integrated, stock, integrated, stock != null, company, id);
    }

    private Product read(long company, long id) {
        Row product = product(company, id, false);
        var options = options(company, id, product.reference());
        Option simple = options.size() == 1 && (options.getFirst().simple()
                || (options.getFirst().variant().integrated() && options.getFirst().variant().color() == null
                    && options.getFirst().variant().size() == null)) ? options.getFirst() : null;
        List<String> images = product.imageUrls() == null
                ? options.stream().map(Option::variant).map(Variant::imageUrls).filter(urls -> !urls.isEmpty())
                    .findFirst().map(urls -> List.of(urls.getFirst())).orElse(List.of())
                : decodeUrls(product.imageUrls(), null);
        BigDecimal origin = options.stream().map(Option::variant).map(Variant::sourcePrice)
                .filter(java.util.Objects::nonNull).max(BigDecimal::compareTo).orElse(null);
        String seoTitle = product.seoTitle();
        String seoDescription = product.seoDescription();
        String seoSlug = product.seoSlug();
        boolean needsSuggestion = seoTitle == null || seoDescription == null || (!product.seoSlugLocked() && seoSlug == null);
        if (needsSuggestion) {
            List<String> colors = options.stream()
                    .map(option -> clean(option.variant().color()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            List<String> sizes = options.stream()
                    .map(option -> clean(option.variant().size()))
                    .filter(Objects::nonNull)
                    .distinct()
                    .limit(4)
                    .toList();
            String characteristics = sizes.isEmpty() ? null : "Tamanhos: " + String.join(", ", sizes);
            var suggested = seoService.generate(new ProductSeoService.Input(
                    product.reference(),
                    product.name(),
                    product.description(),
                    categoryName(company, product.categoryId()),
                    colors,
                    characteristics
            ));
            if (seoTitle == null) {
                seoTitle = suggested.seoTitle();
            }
            if (seoDescription == null) {
                seoDescription = suggested.seoDescription();
            }
            if (!product.seoSlugLocked() && seoSlug == null) {
                seoSlug = suggested.seoSlug();
            }
        }
        String scope = product.sharingScope() == null ? "EXCLUSIVE" : product.sharingScope();
        boolean shared = "SHARED".equals(scope);
        boolean canEditCore = accessResolver.isSuperAdmin() || !shared;
        return new Product(id, product.source(), product.reference(), product.name(), product.description(),
                product.categoryId(), product.supplierId(), product.salePrice(), origin, CatalogPricingService.calculateMarkup(origin, product.salePrice()),
                images, simple == null ? null : simple.variant(),
                simple == null ? options.stream().map(Option::variant).toList() : List.of(), revision(product, options),
                seoTitle, seoDescription, seoSlug,
                product.seoTitleCustom(), product.seoDescriptionCustom(), product.seoSlugCustom(),
                product.seoSlugLocked(), scope, shared, canEditCore);
    }

    private Row product(long company, long id, boolean lock) {
        return jdbc.query("""
                select p.id, p.source, coalesce(cp.display_reference, p.reference) as reference,
                       """ + CatalogQueryRepository.PRODUCT_NAME + """
                       as name,
                       """ + CatalogQueryRepository.PRODUCT_DESCRIPTION + """
                       as description,
                       coalesce(cp.category_id, p.category_id) as category_id, cp.supplier_id, cp.sale_price,
                       coalesce(cp.image_urls, p.image_urls) as image_urls, cp.updated_at,
                       cp.seo_title, cp.seo_description, cp.seo_slug,
                       cp.seo_title_custom, cp.seo_description_custom, cp.seo_slug_custom,
                       false as seo_slug_locked, p.sharing_scope, p.owner_company_id
                from catalog_company_products cp join catalog_products p on p.id = cp.product_id
                where cp.company_id = ? and p.id = ? and p.active and cp.active
                  and (p.owner_company_id = cp.company_id or p.owner_company_id is null or exists (
                      select 1 from catalog_product_shares s
                      where s.product_id = p.id and s.company_id = cp.company_id and s.active = true
                  ))
                """ + (lock ? " for update of cp" : ""), (rs, row) -> new Row(rs.getLong("id"), rs.getString("source"),
                rs.getString("reference"), rs.getString("name"), rs.getString("description"),
                rs.getObject("category_id", Long.class), rs.getLong("supplier_id"), rs.getBigDecimal("sale_price"), rs.getString("image_urls"),
                rs.getString("updated_at"),
                rs.getString("seo_title"), rs.getString("seo_description"), rs.getString("seo_slug"),
                rs.getBoolean("seo_title_custom"), rs.getBoolean("seo_description_custom"), rs.getBoolean("seo_slug_custom"),
                rs.getBoolean("seo_slug_locked"), rs.getString("sharing_scope"), rs.getObject("owner_company_id", Long.class)),
                company, id).stream().findFirst().orElseThrow(() -> new NotFoundException("Produto não encontrado"));
    }

    private String categoryName(long company, Long categoryId) {
        if (categoryId == null) {
            return null;
        }
        return jdbc.query("select name from categories where company_id = ? and id = ?",
                (rs, row) -> rs.getString(1), company, categoryId).stream().findFirst().orElse(null);
    }

    private List<Option> options(long company, long id, String productReference) {
        return jdbc.query("""
                select v.id, v.external_code is not null as integrated, cv.simple,
                       case when cv.edited then cv.display_reference else v.reference end as reference,
                       case when cv.edited then cv.color else v.primary_color end as color,
                       cv.size, cv.source_price, coalesce(cv.image_urls, v.image_urls) as image_urls, v.image_url, cv.commercial_name,
                       case when cv.confirmation_status = 'CONFIRMED_ABSENT' then 0
                            when cv.stock_reported_in_latest then greatest(cv.source_stock, 0) end as stock
                from catalog_variants v join catalog_company_variants cv on cv.variant_id = v.id
                where cv.company_id = ? and v.product_id = ? and v.active and not cv.hidden
                order by cv.simple, v.id
                """, (rs, row) -> new Option(new Variant(rs.getLong("id"),
                rs.getBoolean("simple") ? productReference : rs.getString("reference"), rs.getString("color"),
                rs.getString("size"), rs.getObject("stock", Long.class), rs.getBigDecimal("source_price"),
                rs.getBoolean("integrated"), decodeUrls(rs.getString("image_urls"), rs.getString("image_url")),
                rs.getString("commercial_name")),
                rs.getBoolean("simple")), company, id);
    }

    private String revision(Row product, List<Option> options) {
        String snapshot = product.id() + "/" + product.updatedAt() + "/" + product.salePrice() + "/"
                + options.stream().map(option -> option.variant().id()).toList();
        return UUID.nameUUIDFromBytes(snapshot.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String encodeUrls(List<String> urls) {
        var unique = new HashSet<String>();
        for (String url : urls) {
            try {
                URI uri = URI.create(url);
                if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        || uri.getHost() == null || uri.getUserInfo() != null || url.length() > 2048 || !unique.add(url)) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException | NullPointerException ex) {
                throw new BusinessException("Use URLs HTTP ou HTTPS válidas e sem duplicatas em cada galeria");
            }
        }
        try {
            return mapper.writeValueAsString(urls);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<String> decodeUrls(String value, String origin) {
        if (value == null) {
            return origin == null ? List.of() : List.of(origin);
        }
        try {
            return mapper.readValue(value, URLS);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
