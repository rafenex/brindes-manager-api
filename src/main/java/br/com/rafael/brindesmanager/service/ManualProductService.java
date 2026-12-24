package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.dto.request.ProductRequest;
import br.com.rafael.brindesmanager.dto.response.ProductDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import br.com.rafael.brindesmanager.entity.CatalogProduct;
import br.com.rafael.brindesmanager.entity.CatalogVariant;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.CatalogProductRepository;
import br.com.rafael.brindesmanager.repository.CatalogVariantRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ManualProductService {

    public record ResolvedVariant(CatalogVariant variant, String reference, String name) {}

    private record ManualRow(Long variantId, Long productId, String reference, String name, String description,
                             Boolean active, Long categoryId, String categoryName, OffsetDateTime createdAt,
                             OffsetDateTime updatedAt, BigDecimal basePrice, Long supplierId) {}

    private final CatalogProductRepository products;
    private final CatalogVariantRepository variants;
    private final CategoryService categoryService;
    private final CurrentUserService currentUserService;
    private final JdbcTemplate jdbc;
    private final SupplierService suppliers;
    private final ImageStorageService imageStorageService;

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        Company company = currentUserService.getCurrentUser().getCompany();
        long supplier = suppliers.requireActiveSupplier(company.getId(), request.supplierId());
        Category category = request.categoryId() == null
                ? categoryService.createForProduct(request.newCategoryName())
                : categoryService.lockActiveCategory(request.categoryId());
        requireAvailable(company.getId(), request.reference(), null);

        CatalogProduct product = createProduct(company, category, request.reference(), request.name(),
                request.description());
        CatalogVariant variant = createVariant(product, company, request.reference(), request.name(),
                request.description());
        link(company.getId(), product.getId(), variant.getId(), category.getId(), request.basePrice(), supplier);
        return response(product, variant, category, request.basePrice(), supplier);
    }

    @Transactional
    public ResolvedVariant createForOrder(String reference, String name, String description, BigDecimal basePrice,
                                          Long supplierId, Category category) {
        Company company = currentUserService.getCurrentUser().getCompany();
        long supplier = suppliers.requireActiveSupplier(company.getId(), supplierId);
        requireAvailable(company.getId(), reference, null);

        CatalogProduct product = createProduct(company, category, reference, name, description);
        CatalogVariant variant = createVariant(product, company, reference, name, description);
        link(company.getId(), product.getId(), variant.getId(), category.getId(), basePrice, supplier);
        return new ResolvedVariant(variant, product.getReference(), product.getName());
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll(Long categoryId) {
        Long companyId = currentUserService.getCurrentCompanyId();
        String sql = """
                select v.id as variant_id, p.id as product_id, coalesce(cp.display_reference, p.reference) as reference,
                       coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, p.reference) as name,
                       coalesce(nullif(btrim(cp.display_description), ''), nullif(btrim(p.shared_description), ''), p.description) as description,
                       (p.active and cp.active) as active,
                       coalesce(cp.category_id, p.category_id) as category_id, c.name as category_name, p.created_at, p.updated_at,
                       cp.sale_price as base_price, cp.supplier_id
                from catalog_variants v
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id)
                where (v.owner_company_id = ? or exists (
                        select 1 from catalog_product_shares s
                        where s.product_id = p.id and s.company_id = ? and s.active = true
                    )) and p.source = 'MANUAL' and v.active and p.active and cp.active and not cv.hidden
                """ + (categoryId == null ? "" : " and coalesce(cp.category_id, p.category_id) = ?\n")
                + " order by lower(coalesce(cp.display_name, p.shared_name, p.name, p.reference)), p.reference";
        Object[] args = categoryId == null
                ? new Object[]{companyId, companyId, companyId}
                : new Object[]{companyId, companyId, companyId, categoryId};
        return jdbc.query(sql, (rs, row) -> response(rs), args);
    }

    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();
        return jdbc.query("""
                select v.id as variant_id, p.id as product_id, coalesce(cp.display_reference, p.reference) as reference,
                       coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, p.reference) as name,
                       coalesce(nullif(btrim(cp.display_description), ''), nullif(btrim(p.shared_description), ''), p.description) as description,
                       (p.active and cp.active) as active,
                       coalesce(cp.category_id, p.category_id) as category_id, c.name as category_name, p.created_at, p.updated_at,
                       cp.sale_price as base_price, cp.supplier_id
                from catalog_variants v
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id)
                where v.id = ? and (v.owner_company_id = ? or exists (
                        select 1 from catalog_product_shares s
                        where s.product_id = p.id and s.company_id = ? and s.active = true
                    )) and p.source = 'MANUAL' and v.active and p.active and cp.active and not cv.hidden
                """, (rs, row) -> response(rs), companyId, id, companyId, companyId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Produto não encontrado"));
    }

    @Transactional
    public ProductResponse update(Long id, ProductRequest request) {
        Long companyId = currentUserService.getCurrentCompanyId();
        ManualRow current = requireRow(companyId, id, true);
        requireAvailable(companyId, request.reference(), current.productId());

        long supplier = suppliers.requireActiveSupplier(companyId, request.supplierId());
        Category category = categoryService.lockActiveCategory(request.categoryId());
        try {
            jdbc.update("""
                update catalog_products
                set reference = ?, name = ?, description = ?, category_id = ?, updated_at = now()
                where id = ? and owner_company_id = ? and source = 'MANUAL'
                """, request.reference(), request.name(), request.description(), category.getId(),
                current.productId(), companyId);
            jdbc.update("""
                update catalog_variants
                set reference = ?, name = ?, description = ?, updated_at = now()
                where id = ? and owner_company_id = ?
                """, request.reference(), request.name(), request.description(), id, companyId);
        } catch (DuplicateKeyException conflict) {
            throw new ProductReferenceConflictException(request.reference());
        }
        jdbc.update("""
                update catalog_company_products
                set sale_price = ?, supplier_id = ?, updated_at = now()
                where company_id = ? and product_id = ?
                """, request.basePrice(), supplier, companyId, current.productId());

        return findById(id);
    }

    @Transactional
    public void delete(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();
        ManualRow current = requireRow(companyId, id, true);
        List<String> candidateUrls = jdbc.queryForList("""
                select distinct u from (
                    select jsonb_array_elements_text(cp.image_urls) as u
                    from catalog_company_products cp
                    where cp.company_id = ? and cp.product_id = ? and cp.image_urls is not null
                    union
                    select jsonb_array_elements_text(cv.image_urls) as u
                    from catalog_company_variants cv
                    join catalog_variants v on v.id = cv.variant_id
                    where cv.company_id = ? and v.product_id = ? and cv.image_urls is not null
                    union
                    select v.image_url as u
                    from catalog_variants v
                    where v.product_id = ? and v.owner_company_id = ? and v.image_url is not null
                ) imgs
                where u is not null and btrim(u) <> ''
                """, String.class, companyId, current.productId(), companyId, current.productId(), current.productId(), companyId);
        Boolean isSharedOrMultiLinked = jdbc.queryForObject("""
                select (
                    exists(select 1 from catalog_products where id = ? and sharing_scope = 'SHARED')
                    or exists(select 1 from catalog_company_products where product_id = ? and company_id <> ? and active = true)
                    or exists(select 1 from catalog_product_shares where product_id = ? and company_id <> ? and active = true)
                )
                """, Boolean.class, current.productId(), current.productId(), companyId, current.productId(), companyId);

        jdbc.update("""
                update catalog_company_products
                set active = false, own_site_published = false, own_site_published_at = null,
                    unlinked_at = now(), updated_at = now()
                where company_id = ? and product_id = ?
                """, companyId, current.productId());
        jdbc.update("""
                update catalog_product_shares
                set active = false, revoked_at = now()
                where product_id = ? and company_id = ? and active = true
                """, current.productId(), companyId);

        if (!Boolean.TRUE.equals(isSharedOrMultiLinked)) {
            jdbc.update("""
                    update catalog_products set active = false, updated_at = now()
                    where id = ? and owner_company_id = ? and source = 'MANUAL'
                    """, current.productId(), companyId);
            jdbc.update("""
                    update catalog_variants set active = false, updated_at = now()
                    where product_id = ? and owner_company_id = ?
                    """, current.productId(), companyId);
        }
        imageStorageService.scheduleCleanupAfterCommit(companyId, candidateUrls);
    }

    @Transactional(readOnly = true)
    public List<ProductDropdownResponse> findAllDropdown() {
        Long companyId = currentUserService.getCurrentCompanyId();
        return jdbc.query("""
                select v.id as variant_id, p.reference, p.name, p.active, cp.sale_price as base_price
                from catalog_variants v
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                where v.owner_company_id = ? and p.source = 'MANUAL'
                order by lower(coalesce(p.name, p.reference)), p.reference
                """, (rs, row) -> new ProductDropdownResponse(
                        rs.getLong("variant_id"),
                        rs.getString("reference"),
                        rs.getString("name"),
                        rs.getBigDecimal("base_price"),
                        rs.getBoolean("active")), companyId, companyId);
    }

    private ManualRow requireRow(Long companyId, Long id, boolean activeOnly) {
        String sql = """
                select v.id as variant_id, p.id as product_id, coalesce(cp.display_reference, p.reference) as reference,
                       coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, p.reference) as name,
                       coalesce(nullif(btrim(cp.display_description), ''), nullif(btrim(p.shared_description), ''), p.description) as description,
                       (p.active and cp.active) as active,
                       coalesce(cp.category_id, p.category_id) as category_id, c.name as category_name, p.created_at, p.updated_at,
                       cp.sale_price as base_price, cp.supplier_id
                from catalog_variants v
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id)
                where v.id = ? and (v.owner_company_id = ? or exists (
                        select 1 from catalog_product_shares s
                        where s.product_id = p.id and s.company_id = ? and s.active = true
                    )) and p.source = 'MANUAL'
                """ + (activeOnly ? " and v.active and p.active and cp.active and not cv.hidden" : "");
        return jdbc.query(sql, (rs, row) -> row(rs), companyId, id, companyId, companyId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Produto não encontrado"));
    }

    private void requireAvailable(Long companyId, String reference, Long ignoredProductId) {
        String sql = """
                select exists (
                    select 1 from catalog_products p
                    where p.owner_company_id = ? and p.source = 'MANUAL' and lower(p.reference) = lower(?)
                """ + (ignoredProductId == null ? "" : " and p.id <> ?\n") + ")";
        Boolean exists = ignoredProductId == null
                ? jdbc.queryForObject(sql, Boolean.class, companyId, reference)
                : jdbc.queryForObject(sql, Boolean.class, companyId, reference, ignoredProductId);
        if (Boolean.TRUE.equals(exists)) {
            throw new ProductReferenceConflictException(reference);
        }
    }

    private CatalogProduct createProduct(Company company, Category category, String reference, String name,
                                         String description) {
        return products.save(CatalogProduct.builder()
                .ownerCompany(company)
                .source("MANUAL")
                .reference(reference)
                .name(name)
                .description(description)
                .category(category)
                .active(true)
                .build());
    }

    private CatalogVariant createVariant(CatalogProduct product, Company company, String reference, String name,
                                         String description) {
        return variants.save(CatalogVariant.builder()
                .product(product)
                .ownerCompany(company)
                .reference(reference)
                .name(name)
                .description(description)
                .active(true)
                .build());
    }

    private void link(Long companyId, Long productId, Long variantId, Long categoryId, BigDecimal salePrice, long supplier) {
        jdbc.update("""
                insert into catalog_company_products (company_id, product_id, category_id, sale_price, supplier_id, active)
                values (?, ?, ?, ?, ?, true) on conflict (company_id, product_id) do nothing
                """, companyId, productId, categoryId, salePrice, supplier);
        jdbc.update("""
                insert into catalog_company_variants (company_id, variant_id, simple, confirmation_status)
                values (?, ?, true, 'PRESENT')
                """, companyId, variantId);
    }

    private ProductResponse response(ManualRow row) {
        return new ProductResponse(row.variantId(), row.reference(), row.name(), row.description(), row.basePrice(),
                row.active(), row.categoryId(), row.categoryName(),
                local(row.createdAt()), local(row.updatedAt()), "MANUAL", row.supplierId());
    }

    private ProductResponse response(CatalogProduct product, CatalogVariant variant, Category category,
                                     BigDecimal basePrice, long supplier) {
        return new ProductResponse(variant.getId(), product.getReference(), product.getName(),
                product.getDescription(), basePrice, product.getActive(), category.getId(), category.getName(),
                local(product.getCreatedAt()), local(product.getUpdatedAt()), "MANUAL", supplier);
    }

    private java.time.LocalDateTime local(OffsetDateTime value) {
        return value == null ? null : value.toLocalDateTime();
    }

    private ManualRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ManualRow(rs.getLong("variant_id"), rs.getLong("product_id"), rs.getString("reference"),
                rs.getString("name"), rs.getString("description"), rs.getBoolean("active"),
                rs.getObject("category_id", Long.class), rs.getString("category_name"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class),
                rs.getBigDecimal("base_price"), rs.getLong("supplier_id"));
    }

    private ProductResponse response(java.sql.ResultSet rs) {
        try {
            return response(row(rs));
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
