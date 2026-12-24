package br.com.rafael.brindesmanager.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class PublicCatalogRepository {

    public record PublicBanner(Long id, String imageUrl, String title, String linkUrl) {}

    public record PublicCategory(Long id, String name, String imageUrl, List<String> previewImages, long productCount) {}

    public record PublicProductCard(Long id, String reference, String name, Long categoryId,
                                    String categoryName, String imageUrl, List<String> previewImages,
                                    BigDecimal estimatedPrice) {}

    public record PublicVariant(Long id, String reference, String name, String primaryColor,
                                String secondaryColor, String size, BigDecimal height, BigDecimal width,
                                BigDecimal depth, BigDecimal weightGrams, String imageUrl,
                                List<String> imageUrls, BigDecimal estimatedPrice) {}

    public record PublicProductDetail(Long id, String reference, String name, String description,
                                      Long categoryId, String categoryName, String imageUrl,
                                      List<String> imageUrls, BigDecimal estimatedPrice,
                                      List<PublicVariant> variants) {}

    public record ProductPage(List<PublicProductCard> items, int page, int size, long totalItems) {}

    private static final String PRODUCT_ACCESS_CLAUSE = """
            and cp.active = true
            and (p.owner_company_id is null
                 or p.owner_company_id = cp.company_id
                 or exists (
                     select 1 from catalog_product_shares s
                     where s.product_id = p.id and s.company_id = cp.company_id and s.active = true
                 ))
            """;

    private static final String PRODUCT_FIRST_IMAGE = """
            coalesce(
                (select elem from jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls)) as elem
                 where nullif(btrim(elem), '') is not null limit 1),
                (select coalesce(
                    (select ve from jsonb_array_elements_text(coalesce(cv.image_urls, v.image_urls)) as ve
                     where nullif(btrim(ve), '') is not null limit 1),
                    nullif(btrim(v.image_url), '')
                 )
                 from catalog_variants v
                 join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                 where v.product_id = p.id and v.active and not cv.hidden
                   and (nullif(btrim(v.image_url), '') is not null or coalesce(cv.image_urls, v.image_urls) is not null)
                 order by v.id limit 1)
            )
            """;

    private static final String VARIANT_COLOR_KEY = """
            lower(coalesce(
                nullif(
                    concat_ws(' / ',
                        nullif(btrim(case when cv.edited then cv.color else v.primary_color end), ''),
                        nullif(btrim(v.secondary_color), '')
                    ),
                    ''
                ),
                v.id::text
            ))
            """;

    private static final String PRODUCT_PREVIEW_IMAGES = """
            case
                when exists (
                    select 1 from jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls, '[]'::jsonb)) as elem
                    where nullif(btrim(elem), '') is not null
                ) then array[(
                    select elem from jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls)) as elem
                    where nullif(btrim(elem), '') is not null limit 1
                )]
                else coalesce((
                    select array_agg(sub.img order by sub.ord_color, sub.ord_id)
                    from (
                        select distinct on (""" + " " + VARIANT_COLOR_KEY + """
                        )
                               coalesce(
                                   (select ve from jsonb_array_elements_text(coalesce(cv.image_urls, v.image_urls)) as ve
                                    where nullif(btrim(ve), '') is not null limit 1),
                                   nullif(btrim(v.image_url), '')
                               ) as img,
                               """ + " " + VARIANT_COLOR_KEY + """
                               as ord_color,
                               v.id as ord_id
                        from catalog_variants v
                        join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                        where v.product_id = p.id and v.active and not cv.hidden
                          and (nullif(btrim(v.image_url), '') is not null or coalesce(cv.image_urls, v.image_urls) is not null)
                        order by""" + " " + VARIANT_COLOR_KEY + """
                        , v.id
                        limit 4
                    ) sub
                    where sub.img is not null
                ), array[]::text[])
            end
            """;

    private static final String PRODUCT_ESTIMATED_PRICE = "cp.sale_price";

    private final JdbcTemplate jdbc;

    public List<PublicBanner> banners(long companyId) {
        return jdbc.query("""
                select id, image_url, title, link_url
                from company_site_banners
                where company_id = ?
                  and active = true
                order by sort_order asc, id asc
                """, (rs, row) -> new PublicBanner(
                rs.getLong("id"),
                rs.getString("image_url"),
                rs.getString("title"),
                rs.getString("link_url")
        ), companyId);
    }

    public List<PublicCategory> categories(long companyId) {
        return categories(companyId, false);
    }

    public List<PublicCategory> homeCategories(long companyId) {
        List<PublicCategory> featured = categories(companyId, true);
        return featured.isEmpty() ? categories(companyId, false) : featured;
    }

    private List<PublicCategory> categories(long companyId, boolean featuredOnly) {
        String featuredClause = featuredOnly ? " and c.public_featured = true " : "";
        return jdbc.query("""
                with published as (
                    select p.id as product_id,
                           coalesce(cp.category_id, p.category_id) as category_id,
                           """ + CatalogQueryRepository.PRODUCT_NAME + """
                           as display_name,
                           """ + PRODUCT_FIRST_IMAGE + """
                           as product_image,
                           """ + PRODUCT_PREVIEW_IMAGES + """
                           as product_preview_images
                    from catalog_company_products cp
                    join catalog_products p on p.id = cp.product_id
                    where cp.company_id = ?
                      and cp.own_site_published = true
                      and p.active = true
                      """ + PRODUCT_ACCESS_CLAUSE + """
                ),
                category_fallback as (
                    select distinct on (pub.category_id)
                           pub.category_id,
                           pub.product_image,
                           pub.product_preview_images
                    from published pub
                    where cardinality(pub.product_preview_images) > 0
                    order by pub.category_id, lower(pub.display_name), pub.product_id
                )
                select c.id,
                       c.name,
                       c.public_featured,
                       c.public_sort_order,
                       coalesce(nullif(btrim(c.image_url), ''), cf.product_image) as resolved_image,
                       case
                           when nullif(btrim(c.image_url), '') is not null then array[btrim(c.image_url)]
                           else coalesce(cf.product_preview_images, array[]::text[])
                       end as preview_images,
                       count(pub.product_id) as product_count
                from categories c
                join published pub on pub.category_id = c.id
                left join category_fallback cf on cf.category_id = c.id
                where c.company_id = ? and c.active = true
                """ + featuredClause + """
                group by c.id, c.name, c.image_url, c.public_featured, c.public_sort_order, cf.product_image, cf.product_preview_images
                having count(pub.product_id) > 0
                order by c.public_featured desc, c.public_sort_order asc, lower(c.name) asc, c.id asc
                """, (rs, row) -> new PublicCategory(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("resolved_image"),
                readArray(rs, "preview_images"),
                rs.getLong("product_count")
        ), companyId, companyId);
    }

    public List<PublicProductCard> featuredProducts(long companyId) {
        List<PublicProductCard> explicit = jdbc.query("""
                select p.id,
                       coalesce(cp.display_reference, p.reference) as reference,
                       """ + CatalogQueryRepository.PRODUCT_NAME + """
                       as display_name,
                       c.id as category_id,
                       c.name as category_name,
                       """ + PRODUCT_FIRST_IMAGE + """
                       as image_url,
                       """ + PRODUCT_PREVIEW_IMAGES + """
                       as preview_images,
                       """ + PRODUCT_ESTIMATED_PRICE + """
                       as estimated_price
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id and c.active = true
                where cp.company_id = ?
                  and cp.own_site_published = true
                  and cp.own_site_featured = true
                  and p.active = true
                  """ + PRODUCT_ACCESS_CLAUSE + """
                order by cp.own_site_featured_order asc, lower(""" + CatalogQueryRepository.PRODUCT_NAME + """
                ) asc, p.id asc
                limit 16
                """, (rs, row) -> new PublicProductCard(
                rs.getLong("id"),
                rs.getString("reference"),
                rs.getString("display_name"),
                rs.getObject("category_id", Long.class),
                rs.getString("category_name"),
                rs.getString("image_url"),
                readArray(rs, "preview_images"),
                rs.getBigDecimal("estimated_price")
        ), companyId);
        if (!explicit.isEmpty()) {
            return explicit;
        }
        return products(companyId, null, null, 0, 8).items();
    }

    public ProductPage products(long companyId, Long categoryId, String query, int page, int size) {
        StringBuilder where = new StringBuilder("""
                where cp.company_id = ?
                  and cp.own_site_published = true
                  and p.active = true
                  """ + PRODUCT_ACCESS_CLAUSE);
        List<Object> args = new ArrayList<>();
        args.add(companyId);

        if (categoryId != null) {
            where.append(" and coalesce(cp.category_id, p.category_id) = ? ");
            args.add(categoryId);
        }
        if (query != null && !query.isBlank()) {
            String like = "%" + query.trim().toLowerCase() + "%";
            where.append("""
                     and (
                        lower(coalesce(cp.display_name, p.shared_name, p.name, '')) like ?
                        or lower(coalesce(cp.display_reference, p.reference, '')) like ?
                        or exists (
                            select 1 from catalog_variants v
                            join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                            where v.product_id = p.id and v.active and not cv.hidden
                              and lower(coalesce(v.reference, '')) like ?
                        )
                     )
                    """);
            args.add(like);
            args.add(like);
            args.add(like);
        }

        Long total = jdbc.queryForObject("""
                select count(*)
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                """ + where, Long.class, args.toArray());
        long totalItems = total == null ? 0L : total;
        if (totalItems == 0L) {
            return new ProductPage(List.of(), page, size, 0L);
        }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);

        List<PublicProductCard> items = jdbc.query("""
                select p.id,
                       coalesce(cp.display_reference, p.reference) as reference,
                       """ + CatalogQueryRepository.PRODUCT_NAME + """
                       as display_name,
                       c.id as category_id,
                       c.name as category_name,
                       """ + PRODUCT_FIRST_IMAGE + """
                       as image_url,
                       """ + PRODUCT_PREVIEW_IMAGES + """
                       as preview_images,
                       """ + PRODUCT_ESTIMATED_PRICE + """
                       as estimated_price
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id and c.active = true
                """ + where + """
                order by lower(""" + CatalogQueryRepository.PRODUCT_NAME + """
                ), p.id
                limit ? offset ?
                """, (rs, row) -> new PublicProductCard(
                rs.getLong("id"),
                rs.getString("reference"),
                rs.getString("display_name"),
                rs.getObject("category_id", Long.class),
                rs.getString("category_name"),
                rs.getString("image_url"),
                readArray(rs, "preview_images"),
                rs.getBigDecimal("estimated_price")
        ), pageArgs.toArray());

        return new ProductPage(items, page, size, totalItems);
    }

    public Optional<PublicProductDetail> productDetail(long companyId, long productId) {
        var rows = jdbc.query("""
                select p.id,
                       coalesce(cp.display_reference, p.reference) as reference,
                       """ + CatalogQueryRepository.PRODUCT_NAME + """
                       as display_name,
                       """ + CatalogQueryRepository.PRODUCT_DESCRIPTION + """
                       as description,
                       c.id as category_id,
                       c.name as category_name,
                       """ + PRODUCT_FIRST_IMAGE + """
                       as image_url,
                       case when coalesce(cp.image_urls, p.image_urls) is not null
                            then array(select jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls))) end as images,
                       """ + PRODUCT_ESTIMATED_PRICE + """
                       as estimated_price
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id and c.active = true
                where cp.company_id = ?
                  and cp.product_id = ?
                  and cp.own_site_published = true
                  and p.active = true
                  """ + PRODUCT_ACCESS_CLAUSE, (rs, row) -> {
            List<PublicVariant> variants = variants(companyId, productId);
            List<String> gallery = consolidateImages(readArray(rs, "images"), rs.getString("image_url"), variants);
            String primaryImage = gallery.isEmpty() ? null : gallery.getFirst();
            return new PublicProductDetail(
                    rs.getLong("id"),
                    rs.getString("reference"),
                    rs.getString("display_name"),
                    rs.getString("description"),
                    rs.getObject("category_id", Long.class),
                    rs.getString("category_name"),
                    primaryImage,
                    gallery,
                    rs.getBigDecimal("estimated_price"),
                    variants
            );
        }, companyId, productId);
        return rows.stream().findFirst();
    }

    public Optional<String> resolvePublishedVariantImageUrl(long companyId, long variantId) {
        var rows = jdbc.query("""
                select coalesce(
                           nullif(btrim(case when coalesce(cv.image_urls, v.image_urls) is not null then coalesce(cv.image_urls, v.image_urls)->>0 else null end), ''),
                           nullif(btrim(v.image_url), ''),
                           nullif(btrim(case when coalesce(cp.image_urls, p.image_urls) is not null then coalesce(cp.image_urls, p.image_urls)->>0 else null end), '')
                       ) as image_url
                from catalog_variants v
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = ?
                join catalog_products p on p.id = v.product_id
                join catalog_company_products cp on cp.company_id = cv.company_id and cp.product_id = p.id
                where v.id = ?
                  and v.active = true
                  and not cv.hidden
                  and p.active = true
                  and cp.own_site_published = true
                  """ + PRODUCT_ACCESS_CLAUSE + """
                limit 1
                """, (rs, row) -> rs.getString("image_url"), companyId, variantId);
        return rows.stream()
                .filter(url -> url != null && !url.isBlank())
                .findFirst();
    }

    private List<PublicVariant> variants(long companyId, long productId) {
        return jdbc.query("""
                select v.id,
                       case when cv.edited then coalesce(cv.display_reference, v.reference) else v.reference end as reference,
                       coalesce(cv.commercial_name, v.name, case when cv.edited then cv.color else v.primary_color end, v.reference) as name,
                       case when cv.edited then cv.color else v.primary_color end as primary_color,
                       v.secondary_color,
                       cv.size,
                       v.height,
                       v.width,
                       v.depth,
                       v.weight_grams,
                       case when coalesce(cv.image_urls, v.image_urls) is not null then coalesce(cv.image_urls, v.image_urls)->>0 else v.image_url end as image_url,
                       case when coalesce(cv.image_urls, v.image_urls) is not null then array(select jsonb_array_elements_text(coalesce(cv.image_urls, v.image_urls))) end as images
                from catalog_variants v
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = ?
                where v.product_id = ?
                  and v.active = true
                  and not cv.hidden
                order by lower(coalesce(case when cv.edited then cv.color else v.primary_color end, v.name, v.reference, '')), v.id
                """, (rs, row) -> {
            List<String> imgs = readArray(rs, "images");
            String direct = rs.getString("image_url");
            List<String> merged = new ArrayList<>();
            if (direct != null && !direct.isBlank()) {
                merged.add(direct.trim());
            }
            for (String img : imgs) {
                if (img != null && !img.isBlank() && !merged.contains(img.trim())) {
                    merged.add(img.trim());
                }
            }
            return new PublicVariant(
                    rs.getLong("id"),
                    rs.getString("reference"),
                    rs.getString("name"),
                    rs.getString("primary_color"),
                    rs.getString("secondary_color"),
                    rs.getString("size"),
                    rs.getBigDecimal("height"),
                    rs.getBigDecimal("width"),
                    rs.getBigDecimal("depth"),
                    rs.getBigDecimal("weight_grams"),
                    merged.isEmpty() ? null : merged.getFirst(),
                    merged,
                    null
            );
        }, companyId, productId);
    }

    private static List<String> readArray(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        if (array == null) {
            return List.of();
        }
        String[] values = (String[]) array.getArray();
        if (values == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>(values.length);
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                result.add(value.trim());
            }
        }
        return result;
    }

    private static List<String> consolidateImages(List<String> productImages, String firstImage, List<PublicVariant> variants) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String img : productImages) {
            if (img != null && !img.isBlank()) set.add(img.trim());
        }
        if (firstImage != null && !firstImage.isBlank()) {
            set.add(firstImage.trim());
        }
        for (PublicVariant variant : variants) {
            if (variant.imageUrl() != null && !variant.imageUrl().isBlank()) {
                set.add(variant.imageUrl().trim());
            }
            for (String img : variant.imageUrls()) {
                if (img != null && !img.isBlank()) set.add(img.trim());
            }
        }
        return List.copyOf(set);
    }
}
