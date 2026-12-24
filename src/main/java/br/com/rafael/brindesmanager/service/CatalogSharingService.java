package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.entity.Supplier;
import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CategoryRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.SupplierRepository;
import br.com.rafael.brindesmanager.security.CatalogAccessResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class CatalogSharingService {

    public enum CategoryStrategy { MATCH_OR_CREATE, FIXED_CATEGORY }

    public record CompanySummary(Long id, String name, String code) {}

    public record CompanyLink(Long companyId, String companyName, String companyCode,
                              boolean active, boolean ownSitePublished, Instant grantedAt) {}

    public record ProductSharesResponse(Long productId, String source, String sharingScope,
                                        Long ownerCompanyId, List<CompanyLink> links) {}

    public record ShareTargetRequest(@NotNull Long companyId,
                                     Long supplierId,
                                     @Size(max = 150) String newSupplierName,
                                     CategoryStrategy categoryStrategy,
                                     Long targetCategoryId) {}

    public record ShareRequest(@NotNull Long sourceCompanyId,
                               @NotEmpty @Size(max = 200) List<@NotNull Long> productIds,
                               Boolean promoteCuratedContent,
                               Boolean copySourcePrice,
                               Boolean copySalePrice,
                               Boolean copyMarkup,
                               @NotEmpty List<@NotNull @Valid ShareTargetRequest> targets) {}

    public record ShareItemResult(Long productId, String productReference, String productName,
                                  Long targetCompanyId, String targetCompanyName,
                                  String status, String message) {}

    public record ShareResult(Long sourceCompanyId, String sourceCompanyName,
                              int sharedCount, int ignoredCount, int errorCount,
                              List<ShareItemResult> items) {}

    public record UnlinkRequest(@NotEmpty @Size(max = 200) List<@NotNull Long> productIds,
                                @NotEmpty List<@NotNull Long> targetCompanyIds) {}

    public record UnlinkItemResult(Long productId, Long targetCompanyId, String status, String message) {}

    public record UnlinkResult(int unlinkedCount, int ignoredCount, int errorCount,
                               List<UnlinkItemResult> items) {}

    private record SourceProductRow(long id, String source, String sharingScope, Long ownerCompanyId,
                                    String reference, String effectiveName, String effectiveDescription,
                                    Long sourceCategoryId, String sourceCategoryName,
                                    BigDecimal salePrice, BigDecimal markupPercent,
                                    String effectiveImageUrls) {}

    private record SourceVariantRow(long variantId, BigDecimal sourcePrice, boolean simple, boolean edited,
                                    String displayReference, String color, String size, String commercialName,
                                    String effectiveImageUrls) {}

    private final JdbcTemplate jdbc;
    private final CatalogAccessResolver accessResolver;
    private final CompanyRepository companyRepository;
    private final SupplierRepository supplierRepository;
    private final CategoryRepository categoryRepository;
    private final SupplierService supplierService;
    private final ImageStorageService imageStorageService;

    @Transactional(readOnly = true)
    public List<CompanySummary> listCompanies() {
        accessResolver.requireSuperAdmin();
        return companyRepository.findAllByActiveTrueOrderByNameAsc().stream()
                .map(c -> new CompanySummary(c.getId(), c.getName(), c.getCode()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ProductSharesResponse getProductShares(long productId) {
        accessResolver.requireSuperAdmin();
        var product = jdbc.query("""
                select id, source, sharing_scope, owner_company_id
                from catalog_products
                where id = ? and active = true
                """, (rs, row) -> new Object[]{
                rs.getLong("id"),
                rs.getString("source"),
                rs.getString("sharing_scope"),
                rs.getObject("owner_company_id", Long.class)
        }, productId).stream().findFirst().orElseThrow(() -> new NotFoundException("Produto não encontrado"));

        List<CompanyLink> links = jdbc.query("""
                select c.id as company_id, c.name as company_name, c.code as company_code,
                       cp.active, cp.own_site_published,
                       coalesce(s.granted_at, cp.created_at::timestamptz) as granted_at
                from catalog_company_products cp
                join companies c on c.id = cp.company_id and c.active = true
                left join catalog_product_shares s on s.product_id = cp.product_id and s.company_id = cp.company_id
                where cp.product_id = ? and cp.active = true
                order by lower(c.name), c.id
                """, (rs, row) -> {
            Timestamp ts = rs.getTimestamp("granted_at");
            return new CompanyLink(
                    rs.getLong("company_id"),
                    rs.getString("company_name"),
                    rs.getString("company_code"),
                    rs.getBoolean("active"),
                    rs.getBoolean("own_site_published"),
                    ts == null ? null : ts.toInstant()
            );
        }, productId);

        return new ProductSharesResponse(
                (Long) product[0],
                (String) product[1],
                (String) product[2],
                (Long) product[3],
                links
        );
    }

    @Transactional
    public ShareResult share(ShareRequest request) {
        AppUser actor = accessResolver.requireSuperAdmin();
        Company sourceCompany = companyRepository.findByIdAndActiveTrue(request.sourceCompanyId())
                .orElseThrow(() -> new NotFoundException("Empresa de origem não encontrada"));

        boolean promoteCurated = request.promoteCuratedContent() == null || request.promoteCuratedContent();
        boolean copySourcePrice = request.copySourcePrice() == null || request.copySourcePrice();
        boolean copySalePrice = request.copySalePrice() == null || request.copySalePrice();
        boolean copyMarkup = request.copyMarkup() == null || request.copyMarkup();

        // Deduplica produtos preservando ordem
        List<Long> productIds = new ArrayList<>(new LinkedHashSet<>(request.productIds()));

        // Deduplica targets por companyId preservando ordem
        Map<Long, ShareTargetRequest> targetsByCompany = new LinkedHashMap<>();
        for (ShareTargetRequest target : request.targets()) {
            targetsByCompany.putIfAbsent(target.companyId(), target);
        }

        // Lock ordenado por companyId para evitar deadlocks em compartilhamentos concorrentes
        TreeSet<Long> companyIdsToLock = new TreeSet<>();
        companyIdsToLock.add(sourceCompany.getId());
        companyIdsToLock.addAll(targetsByCompany.keySet());
        Map<Long, Company> companiesById = new HashMap<>();
        for (Long cid : companyIdsToLock) {
            companyRepository.findLockedById(cid).filter(c -> Boolean.TRUE.equals(c.getActive()))
                    .ifPresent(c -> companiesById.put(cid, c));
        }

        // Pré-resolve fornecedor e valida categoria fixa por empresa de destino
        Map<Long, Long> resolvedSuppliers = new HashMap<>();
        Map<Long, String> targetErrors = new HashMap<>();
        for (ShareTargetRequest target : targetsByCompany.values()) {
            long targetCid = target.companyId();
            Company targetCompany = companiesById.get(targetCid);
            if (targetCompany == null) {
                targetErrors.put(targetCid, "Empresa de destino não encontrada ou inativa");
                continue;
            }
            if (targetCid == sourceCompany.getId()) {
                continue;
            }
            try {
                long supplierId = resolveOrCreateSupplier(targetCompany, target);
                resolvedSuppliers.put(targetCid, supplierId);
                CategoryStrategy strategy = target.categoryStrategy() == null
                        ? CategoryStrategy.MATCH_OR_CREATE : target.categoryStrategy();
                if (strategy == CategoryStrategy.FIXED_CATEGORY) {
                    if (target.targetCategoryId() == null) {
                        throw new BusinessException("Selecione a categoria de destino para a empresa " + targetCompany.getName());
                    }
                    categoryRepository.findByIdAndCompanyIdAndActiveTrue(target.targetCategoryId(), targetCid)
                            .orElseThrow(() -> new BusinessException("Categoria de destino não encontrada ou inativa"));
                }
            } catch (RuntimeException ex) {
                targetErrors.put(targetCid, ex.getMessage() == null ? "Erro ao validar empresa de destino" : ex.getMessage());
            }
        }

        List<ShareItemResult> results = new ArrayList<>();
        int sharedCount = 0;
        int ignoredCount = 0;
        int errorCount = 0;

        for (Long productId : productIds) {
            Optional<SourceProductRow> sourceOpt = loadSourceProduct(sourceCompany.getId(), productId);
            if (sourceOpt.isEmpty()) {
                for (ShareTargetRequest target : targetsByCompany.values()) {
                    Company targetCompany = companiesById.get(target.companyId());
                    results.add(new ShareItemResult(
                            productId, null, null,
                            target.companyId(),
                            targetCompany == null ? null : targetCompany.getName(),
                            "ERROR",
                            "Produto não encontrado ou inativo na empresa de origem"
                    ));
                    errorCount++;
                }
                continue;
            }
            SourceProductRow sourceProduct = sourceOpt.get();
            List<SourceVariantRow> sourceVariants = loadSourceVariants(sourceCompany.getId(), productId);

            boolean promotedForThisProduct = false;

            for (ShareTargetRequest target : targetsByCompany.values()) {
                long targetCid = target.companyId();
                Company targetCompany = companiesById.get(targetCid);
                String targetName = targetCompany == null ? null : targetCompany.getName();

                if (targetErrors.containsKey(targetCid)) {
                    results.add(new ShareItemResult(
                            productId, sourceProduct.reference(), sourceProduct.effectiveName(),
                            targetCid, targetName, "ERROR", targetErrors.get(targetCid)
                    ));
                    errorCount++;
                    continue;
                }

                if (targetCid == sourceCompany.getId() || hasActiveLink(targetCid, productId)) {
                    results.add(new ShareItemResult(
                            productId, sourceProduct.reference(), sourceProduct.effectiveName(),
                            targetCid, targetName, "IGNORED", "Produto já possui vínculo ativo nesta empresa"
                    ));
                    ignoredCount++;
                    continue;
                }

                try {
                    if (!promotedForThisProduct) {
                        promoteToSharedCore(sourceProduct, sourceVariants, sourceCompany.getId(), actor.getId(), promoteCurated);
                        promotedForThisProduct = true;
                    }

                    long targetSupplierId = resolvedSuppliers.get(targetCid);
                    CategoryStrategy strategy = target.categoryStrategy() == null
                            ? CategoryStrategy.MATCH_OR_CREATE : target.categoryStrategy();
                    Long targetCategoryId = resolveTargetCategory(
                            targetCompany, strategy, target.targetCategoryId(), sourceProduct.sourceCategoryName());

                    BigDecimal copiedSalePrice = copySalePrice ? sourceProduct.salePrice() : null;
                    BigDecimal copiedMarkup = copyMarkup ? sourceProduct.markupPercent() : null;

                    jdbc.update("""
                            insert into catalog_company_products (
                                company_id, product_id, category_id, category_overridden, supplier_id,
                                markup_percent, sale_price, own_site_published, own_site_published_at,
                                active, unlinked_at, updated_at
                            ) values (?, ?, ?, true, ?, ?, ?, false, null, true, null, now())
                            on conflict (company_id, product_id) do update set
                                category_id = excluded.category_id,
                                category_overridden = true,
                                supplier_id = excluded.supplier_id,
                                markup_percent = excluded.markup_percent,
                                sale_price = excluded.sale_price,
                                own_site_published = false,
                                own_site_published_at = null,
                                active = true,
                                unlinked_at = null,
                                updated_at = now()
                            """, targetCid, productId, targetCategoryId, targetSupplierId, copiedMarkup, copiedSalePrice);

                    for (SourceVariantRow variant : sourceVariants) {
                        BigDecimal copiedCost = copySourcePrice ? variant.sourcePrice() : null;
                        jdbc.update("""
                                insert into catalog_company_variants (
                                    company_id, variant_id, source_price, source_stock, stock_reported_in_latest,
                                    confirmation_status, hidden, simple, edited, display_reference,
                                    color, size, commercial_name, updated_at
                                ) values (?, ?, ?, null, false, 'PRESENT', false, ?, ?, ?, ?, ?, ?, now())
                                on conflict (company_id, variant_id) do update set
                                    source_price = excluded.source_price,
                                    hidden = false,
                                    simple = excluded.simple,
                                    updated_at = now()
                                """, targetCid, variant.variantId(), copiedCost, variant.simple(), variant.edited(),
                                variant.displayReference(), variant.color(), variant.size(), variant.commercialName());
                    }

                    jdbc.update("""
                            insert into catalog_product_shares (
                                product_id, company_id, source_company_id, granted_by_user_id, active, granted_at, revoked_at
                            ) values (?, ?, ?, ?, true, now(), null)
                            on conflict (product_id, company_id) do update set
                                source_company_id = excluded.source_company_id,
                                granted_by_user_id = excluded.granted_by_user_id,
                                active = true,
                                granted_at = now(),
                                revoked_at = null
                            """, productId, targetCid, sourceCompany.getId(), actor.getId());

                    results.add(new ShareItemResult(
                            productId, sourceProduct.reference(), sourceProduct.effectiveName(),
                            targetCid, targetName, "SHARED", "Produto compartilhado com sucesso"
                    ));
                    sharedCount++;
                } catch (RuntimeException ex) {
                    results.add(new ShareItemResult(
                            productId, sourceProduct.reference(), sourceProduct.effectiveName(),
                            targetCid, targetName, "ERROR",
                            ex.getMessage() == null ? "Erro ao compartilhar produto" : ex.getMessage()
                    ));
                    errorCount++;
                }
            }
        }

        return new ShareResult(sourceCompany.getId(), sourceCompany.getName(),
                sharedCount, ignoredCount, errorCount, results);
    }

    @Transactional
    public UnlinkResult unlink(UnlinkRequest request) {
        accessResolver.requireSuperAdmin();
        List<Long> productIds = new ArrayList<>(new LinkedHashSet<>(request.productIds()));
        List<Long> targetCompanyIds = new ArrayList<>(new LinkedHashSet<>(request.targetCompanyIds()));

        List<UnlinkItemResult> items = new ArrayList<>();
        int unlinkedCount = 0;
        int ignoredCount = 0;
        int errorCount = 0;

        for (Long productId : productIds) {
            Boolean exists = jdbc.queryForObject(
                    "select exists(select 1 from catalog_products where id = ?)", Boolean.class, productId);
            if (!Boolean.TRUE.equals(exists)) {
                for (Long cid : targetCompanyIds) {
                    items.add(new UnlinkItemResult(productId, cid, "ERROR", "Produto não encontrado"));
                    errorCount++;
                }
                continue;
            }
            for (Long cid : targetCompanyIds) {
                int updated = jdbc.update("""
                        update catalog_company_products
                        set active = false,
                            own_site_published = false,
                            own_site_published_at = null,
                            unlinked_at = now(),
                            updated_at = now()
                        where company_id = ? and product_id = ? and active = true
                        """, cid, productId);
                jdbc.update("""
                        update catalog_product_shares
                        set active = false, revoked_at = now()
                        where product_id = ? and company_id = ? and active = true
                        """, productId, cid);
                if (updated > 0) {
                    items.add(new UnlinkItemResult(productId, cid, "UNLINKED", "Vínculo removido com segurança"));
                    unlinkedCount++;
                } else {
                    items.add(new UnlinkItemResult(productId, cid, "IGNORED", "Produto não possui vínculo ativo nesta empresa"));
                    ignoredCount++;
                }
            }
        }

        return new UnlinkResult(unlinkedCount, ignoredCount, errorCount, items);
    }

    @Transactional
    public void deleteCentralProduct(long productId) {
        accessResolver.requireSuperAdmin();
        Boolean exists = jdbc.queryForObject(
                "select exists(select 1 from catalog_products where id = ? and active = true)",
                Boolean.class, productId);
        if (!Boolean.TRUE.equals(exists)) {
            throw new NotFoundException("Produto central não encontrado");
        }

        Boolean hasActiveLinks = jdbc.queryForObject("""
                select (
                    exists(select 1 from catalog_company_products where product_id = ? and active = true)
                    or exists(select 1 from catalog_product_shares where product_id = ? and active = true)
                )
                """, Boolean.class, productId, productId);
        if (Boolean.TRUE.equals(hasActiveLinks)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Não é possível excluir o produto central enquanto existirem empresas vinculadas.");
        }

        Boolean hasDependencies = jdbc.queryForObject("""
                select (
                    exists(
                        select 1 from order_items oi
                        join catalog_variants v on v.id = oi.catalog_variant_id
                        where v.product_id = ?
                    )
                    or exists(select 1 from product_instagram_posts where product_id = ?)
                )
                """, Boolean.class, productId, productId);
        if (Boolean.TRUE.equals(hasDependencies)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Não é possível excluir o produto central pois existem pedidos ou registros históricos dependentes.");
        }

        List<String> candidateUrls = jdbc.queryForList("""
                select distinct u from (
                    select jsonb_array_elements_text(p.image_urls) as u
                    from catalog_products p where p.id = ? and p.image_urls is not null
                    union
                    select jsonb_array_elements_text(v.image_urls) as u
                    from catalog_variants v where v.product_id = ? and v.image_urls is not null
                    union
                    select v.image_url as u
                    from catalog_variants v where v.product_id = ? and v.image_url is not null
                ) imgs
                where u is not null and btrim(u) <> ''
                """, String.class, productId, productId, productId);

        jdbc.update("update catalog_products set active = false, updated_at = now() where id = ?", productId);
        jdbc.update("update catalog_variants set active = false, updated_at = now() where product_id = ?", productId);

        if (!candidateUrls.isEmpty()) {
            imageStorageService.scheduleGlobalCleanupAfterCommit(candidateUrls);
        }
    }

    private void promoteToSharedCore(SourceProductRow sourceProduct, List<SourceVariantRow> sourceVariants,
                                     long sourceCompanyId, long actorUserId, boolean promoteCurated) {
        if (promoteCurated) {
            jdbc.update("""
                    update catalog_products
                    set sharing_scope = 'SHARED',
                        shared_name = coalesce(nullif(btrim(shared_name), ''), ?),
                        shared_description = coalesce(nullif(btrim(shared_description), ''), ?),
                        image_urls = coalesce(image_urls, cast(? as jsonb)),
                        updated_at = now()
                    where id = ?
                    """, sourceProduct.effectiveName(), sourceProduct.effectiveDescription(),
                    sourceProduct.effectiveImageUrls(), sourceProduct.id());

            for (SourceVariantRow variant : sourceVariants) {
                if (variant.effectiveImageUrls() != null) {
                    jdbc.update("""
                            update catalog_variants
                            set image_urls = coalesce(image_urls, cast(? as jsonb)), updated_at = now()
                            where id = ?
                            """, variant.effectiveImageUrls(), variant.variantId());
                }
            }

            // Marca imagens promovidas como compartilhadas em stored_images (sem duplicação física no S3)
            List<String> sharedUrls = jdbc.queryForList("""
                    select distinct u from (
                        select jsonb_array_elements_text(p.image_urls) as u
                        from catalog_products p where p.id = ? and p.image_urls is not null
                        union
                        select jsonb_array_elements_text(v.image_urls) as u
                        from catalog_variants v where v.product_id = ? and v.image_urls is not null
                    ) imgs where u is not null and btrim(u) <> ''
                    """, String.class, sourceProduct.id(), sourceProduct.id());
            if (!sharedUrls.isEmpty()) {
                imageStorageService.markUrlsAsShared(sharedUrls);
            }
        } else {
            jdbc.update("""
                    update catalog_products
                    set sharing_scope = 'SHARED', updated_at = now()
                    where id = ?
                    """, sourceProduct.id());
        }

        // Garante registro explícito da empresa de origem em catalog_product_shares
        jdbc.update("""
                insert into catalog_product_shares (
                    product_id, company_id, source_company_id, granted_by_user_id, active, granted_at, revoked_at
                ) values (?, ?, ?, ?, true, now(), null)
                on conflict (product_id, company_id) do update set
                    active = true,
                    revoked_at = null
                """, sourceProduct.id(), sourceCompanyId, sourceCompanyId, actorUserId);
    }

    private long resolveOrCreateSupplier(Company targetCompany, ShareTargetRequest target) {
        if (target.supplierId() != null) {
            return supplierService.requireActiveSupplier(targetCompany.getId(), target.supplierId());
        }
        String newName = target.newSupplierName() == null ? "" : target.newSupplierName().strip();
        if (newName.isBlank()) {
            throw new BusinessException("Selecione ou cadastre um fornecedor para a empresa " + targetCompany.getName());
        }
        // Reutiliza fornecedor existente com mesmo nome normalizado se já houver
        Optional<Supplier> existing = supplierRepository.findAllByCompanyIdOrderByNameAsc(targetCompany.getId()).stream()
                .filter(s -> Boolean.TRUE.equals(s.getActive())
                        && s.getName() != null
                        && s.getName().trim().equalsIgnoreCase(newName))
                .findFirst();
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        Supplier created = Supplier.builder()
                .company(targetCompany)
                .name(newName)
                .integrationType(SupplierIntegrationType.MANUAL)
                .active(true)
                .build();
        return supplierRepository.saveAndFlush(created).getId();
    }

    private Long resolveTargetCategory(Company targetCompany, CategoryStrategy strategy,
                                       Long explicitCategoryId, String sourceCategoryName) {
        if (strategy == CategoryStrategy.FIXED_CATEGORY) {
            return explicitCategoryId;
        }
        String name = sourceCategoryName == null ? "" : sourceCategoryName.strip();
        if (name.isBlank()) {
            name = "Geral";
        }
        final String targetName = name;
        Optional<Category> existing = categoryRepository.findAllByCompanyIdOrderByNameAsc(targetCompany.getId()).stream()
                .filter(c -> c.getName() != null && c.getName().trim().equalsIgnoreCase(targetName))
                .findFirst();
        if (existing.isPresent()) {
            Category cat = existing.get();
            if (!Boolean.TRUE.equals(cat.getActive())) {
                cat.setActive(true);
                categoryRepository.saveAndFlush(cat);
            }
            return cat.getId();
        }
        Category created = Category.builder()
                .company(targetCompany)
                .name(targetName)
                .source("MANUAL")
                .active(true)
                .build();
        return categoryRepository.saveAndFlush(created).getId();
    }

    private boolean hasActiveLink(long companyId, long productId) {
        Boolean linked = jdbc.queryForObject("""
                select exists(
                    select 1 from catalog_company_products
                    where company_id = ? and product_id = ? and active = true
                )
                """, Boolean.class, companyId, productId);
        return Boolean.TRUE.equals(linked);
    }

    private Optional<SourceProductRow> loadSourceProduct(long sourceCompanyId, long productId) {
        return jdbc.query("""
                select p.id, p.source, p.sharing_scope, p.owner_company_id,
                       coalesce(cp.display_reference, p.reference) as reference,
                       coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, p.reference) as effective_name,
                       coalesce(nullif(btrim(cp.display_description), ''), nullif(btrim(p.shared_description), ''), p.description) as effective_description,
                       coalesce(cp.category_id, p.category_id) as source_category_id,
                       c.name as source_category_name,
                       cp.sale_price, cp.markup_percent,
                       coalesce(cp.image_urls, p.image_urls)::text as effective_image_urls
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id
                where cp.company_id = ? and cp.product_id = ? and cp.active = true and p.active = true
                  and (p.owner_company_id is null or p.owner_company_id = cp.company_id or exists (
                      select 1 from catalog_product_shares s
                      where s.product_id = p.id and s.company_id = cp.company_id and s.active = true
                  ))
                """, (rs, row) -> new SourceProductRow(
                rs.getLong("id"),
                rs.getString("source"),
                rs.getString("sharing_scope"),
                rs.getObject("owner_company_id", Long.class),
                rs.getString("reference"),
                rs.getString("effective_name"),
                rs.getString("effective_description"),
                rs.getObject("source_category_id", Long.class),
                rs.getString("source_category_name"),
                rs.getBigDecimal("sale_price"),
                rs.getBigDecimal("markup_percent"),
                rs.getString("effective_image_urls")
        ), sourceCompanyId, productId).stream().findFirst();
    }

    private List<SourceVariantRow> loadSourceVariants(long sourceCompanyId, long productId) {
        return jdbc.query("""
                select v.id as variant_id, cv.source_price, cv.simple, cv.edited,
                       cv.display_reference, cv.color, cv.size, cv.commercial_name,
                       coalesce(cv.image_urls, v.image_urls)::text as effective_image_urls
                from catalog_variants v
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = ?
                where v.product_id = ? and v.active = true and not cv.hidden
                order by v.id
                """, (rs, row) -> new SourceVariantRow(
                rs.getLong("variant_id"),
                rs.getBigDecimal("source_price"),
                rs.getBoolean("simple"),
                rs.getBoolean("edited"),
                rs.getString("display_reference"),
                rs.getString("color"),
                rs.getString("size"),
                rs.getString("commercial_name"),
                rs.getString("effective_image_urls")
        ), sourceCompanyId, productId);
    }
}
