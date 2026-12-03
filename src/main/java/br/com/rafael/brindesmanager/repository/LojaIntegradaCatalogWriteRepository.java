package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Catalog;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Category;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Image;
import br.com.rafael.brindesmanager.service.LojaIntegradaClient.Product;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class LojaIntegradaCatalogWriteRepository {
    private static final int MAX_IMAGES = 30;
    private static final int MAX_DESCRIPTION = 16000;
    private static final String VARIATION_CODE_PREFIX = "LI:";

    public record Result(OffsetDateTime importedAt, int importedProducts, int importedVariants,
                         int createdCategories, int skippedExisting, int skippedConflicts, int skippedInvalid) {
        public int skipped() {
            return skippedExisting + skippedConflicts + skippedInvalid;
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    @Transactional
    public Result persist(long company, long supplier, Catalog catalog) {
        var categoryNames = new HashMap<Long, String>();
        for (Category category : catalog.categories()) {
            categoryNames.put(category.id(), category.name());
        }
        var categories = new HashMap<Long, Long>();
        int categoriesBefore = countCategories(company);
        int products = 0;
        int variants = 0;
        int existing = 0;
        int conflicts = 0;
        int invalid = 0;

        for (Product product : catalog.products()) {
            if (product.removed()) {
                continue;
            }
            String name = clean(product.name());
            if (name == null) {
                invalid++;
                continue;
            }
            if (externalProductExists(company, product.id(), product.sku())) {
                existing++;
                continue;
            }
            String reference = reference(product);
            if (referenceExists(company, reference)) {
                conflicts++;
                continue;
            }
            Long categoryId = categoryId(company, product, categoryNames, categories);
            Long productId = insertProduct(company, product, reference, name, categoryId);
            if (productId == null) {
                existing++;
                continue;
            }
            products++;

            List<String> images = imageUrls(product.images());
            BigDecimal salePrice = product.price();
            if (product.children().isEmpty()) {
                long variantId = insertVariant(productId, company, reference, null, name, description(product.description()),
                        first(images), product.id());
                linkCompanyVariant(company, variantId, product.price(), images, true);
                variants++;
            } else {
                for (Product child : product.children()) {
                    String childName = clean(child.name()) == null ? name : clean(child.name());
                    String childReference = variantReference(company, child);
                    long variantId = insertVariant(productId, company, childReference,
                            VARIATION_CODE_PREFIX + company + ":" + child.id(), childName,
                            description(child.description() == null ? product.description() : child.description()),
                            first(imageUrls(child.images())), child.id());
                    var childImages = imageUrls(child.images());
                    linkCompanyVariant(company, variantId, child.price(), childImages.isEmpty() ? images : childImages,
                            false);
                    variants++;
                    if (child.price() != null && (salePrice == null || child.price().compareTo(salePrice) < 0)) {
                        salePrice = child.price();
                    }
                }
                if (salePrice == null) {
                    salePrice = product.price();
                }
            }
            linkCompanyProduct(company, productId, supplier, salePrice, images);
        }
        int createdCategories = countCategories(company) - categoriesBefore;
        jdbc.update("""
                update loja_integrada_settings set last_import_at = clock_timestamp(),
                    last_import_products = ?, last_import_variants = ?, last_import_skipped = ?
                where company_id = ?
                """, products, variants, existing + conflicts + invalid, company);
        return new Result(OffsetDateTime.now(), products, variants, createdCategories, existing, conflicts, invalid);
    }

    private Long categoryId(long company, Product product, Map<Long, String> names, Map<Long, Long> cache) {
        for (Long externalId : product.categoryIds()) {
            Long cached = cache.get(externalId);
            if (cached != null) {
                return cached;
            }
            String name = names.get(externalId);
            if (name == null) {
                continue;
            }
            Long id = upsertCategory(company, name);
            if (id != null) {
                cache.put(externalId, id);
                return id;
            }
        }
        return null;
    }

    private Long upsertCategory(long company, String name) {
        String normalized = name.strip();
        if (normalized.isEmpty()) {
            return null;
        }
        if (normalized.length() > 150) {
            normalized = normalized.substring(0, 150);
        }
        int inserted = jdbc.update("""
                insert into categories (company_id, name, source, active, created_at)
                values (?, ?, 'LOJA_INTEGRADA', true, now())
                on conflict (company_id, lower(btrim(name))) do nothing
                """, company, normalized);
        if (inserted == 1) {
            return jdbc.queryForObject("""
                    select id from categories where company_id = ? and lower(btrim(name)) = lower(?)
                    """, Long.class, company, normalized);
        }
        Long id = jdbc.query("""
                select id from categories where company_id = ? and lower(btrim(name)) = lower(?)
                """, (row, index) -> row.getLong("id"), company, normalized).stream().findFirst().orElse(null);
        if (id != null) {
            jdbc.update("""
                    update categories set active = true, updated_at = now()
                    where id = ? and not active
                    """, id);
        }
        return id;
    }

    private Long insertProduct(long company, Product product, String reference, String name, Long categoryId) {
        return jdbc.query("""
                insert into catalog_products (owner_company_id, source, reference, name, description, category_id,
                    active, loja_integrada_id, created_at)
                values (?, 'LOJA_INTEGRADA', ?, ?, ?, ?, ?, ?, now())
                on conflict do nothing
                returning id
                """, (row, index) -> row.getLong("id"), company, reference, name, description(product.description()),
                categoryId, product.active(), product.id()).stream().findFirst().orElse(null);
    }

    private long insertVariant(long productId, long company, String reference, String externalCode, String name,
                               String description, String imageUrl, long externalId) {
        return jdbc.queryForObject("""
                insert into catalog_variants (product_id, owner_company_id, reference, external_code, name,
                    description, image_url, active, loja_integrada_id, created_at)
                values (?, ?, ?, ?, ?, ?, ?, true, ?, now())
                returning id
                """, Long.class, productId, company, reference, externalCode, name, description, imageUrl, externalId);
    }

    private void linkCompanyProduct(long company, long productId, long supplier, BigDecimal salePrice,
                                    List<String> images) {
        jdbc.update("""
                insert into catalog_company_products (company_id, product_id, supplier_id, sale_price, image_urls,
                    created_at)
                values (?, ?, ?, ?, cast(? as jsonb), now())
                on conflict (company_id, product_id) do nothing
                """, company, productId, supplier, salePrice, json(images));
    }

    private void linkCompanyVariant(long company, long variantId, BigDecimal sourcePrice, List<String> images,
                                    boolean simple) {
        jdbc.update("""
                insert into catalog_company_variants (company_id, variant_id, source_price, simple,
                    confirmation_status, image_urls, created_at)
                values (?, ?, ?, ?, 'PRESENT', cast(? as jsonb), now())
                on conflict (company_id, variant_id) do nothing
                """, company, variantId, sourcePrice, simple, json(images));
    }

    private boolean externalProductExists(long company, long externalId, String sku) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from catalog_products
                               where owner_company_id = ? and source = 'LOJA_INTEGRADA' and loja_integrada_id = ?
                               union all
                               select 1 from loja_publications where company_id = ?
                                 and (external_id = ? or lower(pending_sku) = lower(?)))
                """, Boolean.class, company, externalId, company, externalId, sku));
    }

    private boolean referenceExists(long company, String reference) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from catalog_products
                    where owner_company_id = ? and source in ('MANUAL', 'LOJA_INTEGRADA')
                      and lower(reference) = lower(?)
                    union all
                    select 1 from catalog_variants
                    where owner_company_id = ? and reference is not null and lower(reference) = lower(?))
                """, Boolean.class, company, reference, company, reference));
    }

    private String variantReference(long company, Product child) {
        String reference = reference(child);
        if (variantReferenceExists(company, reference)) {
            reference = "LI-" + child.id();
        }
        return variantReferenceExists(company, reference) ? null : reference;
    }

    private boolean variantReferenceExists(long company, String reference) {
        if (reference == null) {
            return false;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from catalog_variants
                               where owner_company_id = ? and lower(reference) = lower(?))
                """, Boolean.class, company, reference));
    }

    private int countCategories(long company) {
        return jdbc.queryForObject("""
                select count(*) from categories where company_id = ? and source = 'LOJA_INTEGRADA'
                """, Integer.class, company);
    }

    private static String reference(Product product) {
        String sku = clean(product.sku());
        return sku == null ? "LI-" + product.id() : sku;
    }

    private static String description(String value) {
        if (value == null) {
            return null;
        }
        String text = value.replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replaceAll("\\s+", " ").strip();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_DESCRIPTION ? text.substring(0, MAX_DESCRIPTION) : text;
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String first(List<String> values) {
        return values.isEmpty() ? null : values.getFirst();
    }

    private static List<String> imageUrls(List<Image> images) {
        var urls = new LinkedHashSet<String>();
        for (Image image : images) {
            if (image.url() != null && urls.add(image.url()) && urls.size() == MAX_IMAGES) {
                break;
            }
        }
        return new ArrayList<>(urls);
    }

    private String json(List<String> values) {
        try {
            return mapper.writeValueAsString(values);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
