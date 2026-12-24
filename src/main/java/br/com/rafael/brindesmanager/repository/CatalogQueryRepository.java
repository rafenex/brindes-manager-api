package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository.Summary;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class CatalogQueryRepository {
    public static final String PRODUCT_DESCRIPTION = """
            coalesce(case when nullif(btrim(cp.display_description), '') is not null then cp.display_description end,
            case when nullif(btrim(p.shared_description), '') is not null then p.shared_description end,
            p.description, case when p.source = 'XBZ' then (
                select v.description from catalog_variants v
                where v.product_id = p.id and v.active and v.external_code is not null
                  and nullif(btrim(v.description), '') is not null
                order by v.external_code, v.id limit 1
            ) end)
            """;

    public static final String PRODUCT_NAME = "coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, p.reference)";

    public record LinkedCompany(Long id, String name, String code, boolean published) {}

    public record Group(Long id, String source, String reference, String name, String description,
                        Boolean active, Long categoryId, String categoryName,
                        BigDecimal markupPercent, List<String> imageUrls, boolean categoryActive,
                        BigDecimal salePrice, boolean ownSitePublished, String sharingScope) {
        public Group(Long id, String source, String reference, String name, String description,
                     Boolean active, Long categoryId, String categoryName,
                     BigDecimal markupPercent, List<String> imageUrls, boolean categoryActive,
                     BigDecimal salePrice, boolean ownSitePublished) {
            this(id, source, reference, name, description, active, categoryId, categoryName,
                    markupPercent, imageUrls, categoryActive, salePrice, ownSitePublished, "EXCLUSIVE");
        }

        public Group(Long id, String source, String reference, String name, String description,
                     Boolean active, Long categoryId, String categoryName,
                     BigDecimal markupPercent, List<String> imageUrls, boolean categoryActive, BigDecimal salePrice) {
            this(id, source, reference, name, description, active, categoryId, categoryName,
                    markupPercent, imageUrls, categoryActive, salePrice, false, "EXCLUSIVE");
        }
    }

    public record Variant(Long id, @JsonIgnore String externalCode, String reference, String name, String description,
                          String primaryColor, String secondaryColor, String sourceCategory,
                          String imageUrl, List<String> imageUrls, String size, BigDecimal height, BigDecimal width,
                          BigDecimal depth, BigDecimal weightGrams, Boolean active, BigDecimal sourcePrice, BigDecimal salePrice,
                          Long stockQuantity, Long lastKnownStock, Boolean available, String confirmationStatus, String supplierName,
                          @JsonIgnore boolean simple, String commercialName, @JsonIgnore String sourceReference,
                          @JsonIgnore String supplierImage, @JsonIgnore boolean linkedOption) {}

    public record GroupVariant(Long productId, Variant variant) {}
    public record GroupPage(long total, List<Group> groups, Summary lastSync) {}
    private record PageId(long total, Long id) {}

    public enum SortField { PRODUCT, ORIGIN_PRICE, SALE_PRICE, STOCK }
    public record Sort(SortField field, boolean descending) {
        public static final Sort DEFAULT = new Sort(SortField.PRODUCT, false);
    }

    private static final String STOCK_QUANTITY = """
            case when cv.confirmation_status = 'CONFIRMED_ABSENT' then 0
                 when cv.confirmation_status = 'PRESENT' and cv.stock_reported_in_latest
                 then greatest(cv.source_stock, 0) end
            """;
    private static final String BASE_CTES = """
            company_products as materialized (
                select * from catalog_company_products where company_id = ?
            ),
            visible_variants as materialized (
                select v.product_id, bool_or(v.active) as has_active
                from catalog_company_variants cv
                join catalog_variants v on v.id = cv.variant_id
                where cv.company_id = ? and not cv.hidden
                group by v.product_id
            )
            """;
    private static final String FROM = """
            from company_products cp
            join catalog_products p on p.id = cp.product_id
            left join visible_variants vv on vv.product_id = p.id
            left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id
            """;
    private static final String SELECT_GROUP = """
            select p.id, p.source, coalesce(cp.display_reference, p.reference) as reference,
                   """ + PRODUCT_NAME + """
                   as display_name,
                   """ + PRODUCT_DESCRIPTION + """
                   as description, (p.active and cp.active) as active, c.id as category_id, c.name as category_name,
                   cp.markup_percent, cp.sale_price, cp.own_site_published, p.sharing_scope, c.active as category_active,
                   case when coalesce(cp.image_urls, p.image_urls) is not null
                        then array(select jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls))) end as images
            """;

    private final JdbcTemplate jdbc;

    public List<Long> selection(long company, String query, String source, Boolean priced, Long supplier, Long category) {
        var filter = filter(company, query, source, priced, false, supplier, category);
        return jdbc.queryForList("with " + BASE_CTES + " select p.id " + FROM + filter.sql() + " order by p.id",
                Long.class, arguments(company, filter.arguments()).toArray());
    }

    public List<Group> selectedGroups(long company, List<Long> ids) {
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement(SELECT_GROUP + """
                    from unnest(?::bigint[]) as ids(id)
                    join catalog_products p on p.id = ids.id
                    join catalog_company_products cp on cp.company_id = ? and cp.product_id = p.id
                    left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id
                    """);
            statement.setArray(1, connection.createArrayOf("bigint", ids.toArray()));
            statement.setLong(2, company);
            return statement;
        }, (rs, row) -> readGroup(rs, rs.getLong("id")));
    }

    public GroupPage groups(long company, String query, String source, int size, long offset) {
        return groups(company, query, source, null, size, offset);
    }

    public GroupPage groups(long company, String query, String source, Boolean priced, int size, long offset) {
        return groups(company, query, source, priced, size, offset, false, null);
    }

    public GroupPage groups(long company, String query, String source, Boolean priced, int size, long offset,
                            boolean activeOnly, Long supplierId) {
        return groups(company, query, source, priced, size, offset, activeOnly, supplierId, null);
    }

    public GroupPage groups(long company, String query, String source, Boolean priced, int size, long offset,
                            boolean activeOnly, Long supplierId, Long categoryId) {
        return groups(company, query, source, priced, size, offset, activeOnly, supplierId, categoryId, Sort.DEFAULT);
    }

    public GroupPage groups(long company, String query, String source, Boolean priced, int size, long offset,
                            boolean activeOnly, Long supplierId, Long categoryId, Sort sort) {
        var filter = filter(company, query, source, priced, activeOnly, supplierId, categoryId);
        String sortColumn = sort.field() == SortField.PRODUCT ? "lower(display_name)" : "sort_value";
        String ordering = sortColumn + (sort.descending() ? " desc" : " asc") + " nulls last, "
                + (sort.field() == SortField.PRODUCT ? "" : "lower(display_name), ") + "reference, id";
        List<Object> args = arguments(company, filter.arguments());
        args.add(size);
        args.add(offset);
        var page = jdbc.query("with\n" + BASE_CTES + """
                , matching as (
                    select p.id,
                           coalesce(cp.display_reference, p.reference) as reference,
                           """ + PRODUCT_NAME + """
                           as display_name
                           """ + sortProjection(sort.field(), activeOnly) + """
                """ + FROM + filter.sql() + """
                ), page as (
                    select * from matching
                    order by
                """ + ordering + """
                    limit ? offset ?
                )
                select totals.total, page.*
                from (select count(*) as total from matching) totals
                left join page on true
                order by
                """ + ordering, (rs, row) -> new PageId(rs.getLong("total"),
                rs.getObject("id", Long.class)), args.toArray());
        long total = page.isEmpty() ? 0 : page.getFirst().total();
        var ids = page.stream().map(PageId::id).filter(Objects::nonNull).toList();
        var groupsById = ids.isEmpty() ? java.util.Map.<Long, Group>of()
                : selectedGroups(company, ids).stream()
                        .collect(Collectors.toMap(Group::id, group -> group, (first, second) -> first));
        return new GroupPage(total, ids.stream().map(groupsById::get).filter(Objects::nonNull).toList(),
                summary(company));
    }

    private Summary summary(long company) {
        return jdbc.query(XbzCatalogSyncRepository.SUMMARY_SQL,
                        (rs, row) -> XbzCatalogSyncRepository.readSummary(rs), company)
                .stream().findFirst().orElse(null);
    }

    private static String sortProjection(SortField field, boolean activeOnly) {
        if (field == SortField.PRODUCT) return "";
        String value = switch (field) {
            case ORIGIN_PRICE -> """
                    (array_agg(cv.source_price order by v.external_code nulls last, v.id)
                        filter (where cv.source_price is not null))[1]
                    """;
            case SALE_PRICE -> "case when count(*) > 0 then cp.sale_price end";
            case STOCK -> "sum(" + STOCK_QUANTITY + ")";
            case PRODUCT -> throw new IllegalArgumentException("Campo de ordenação inválido");
        };
        return ", (select " + value + "\n" + """
                from catalog_variants v
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                where v.product_id = p.id and not cv.hidden
                """ + (activeOnly ? " and v.active" : "") + ") as sort_value ";
    }

    private static Group readGroup(java.sql.ResultSet rs, long id) throws java.sql.SQLException {
        return new Group(id, rs.getString("source"), rs.getString("reference"), rs.getString("display_name"),
                rs.getString("description"), rs.getBoolean("active"), rs.getObject("category_id", Long.class),
                rs.getString("category_name"), rs.getBigDecimal("markup_percent"), imageUrls(rs),
                rs.getBoolean("category_active"), rs.getBigDecimal("sale_price"), rs.getBoolean("own_site_published"),
                rs.getString("sharing_scope"));
    }

    public java.util.Map<Long, List<LinkedCompany>> linkedCompaniesByProductIds(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return java.util.Map.of();
        }
        Long[] ids = productIds.toArray(Long[]::new);
        var map = new java.util.HashMap<Long, List<LinkedCompany>>();
        jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select cp.product_id, c.id as company_id, c.name as company_name, c.code as company_code,
                           cp.own_site_published
                    from catalog_company_products cp
                    join companies c on c.id = cp.company_id and c.active = true
                    where cp.product_id = any (?) and cp.active = true
                    order by cp.product_id, lower(c.name), c.id
                    """);
            statement.setArray(1, connection.createArrayOf("bigint", ids));
            return statement;
        }, rs -> {
            long productId = rs.getLong("product_id");
            map.computeIfAbsent(productId, ignored -> new ArrayList<>())
                    .add(new LinkedCompany(
                            rs.getLong("company_id"),
                            rs.getString("company_name"),
                            rs.getString("company_code"),
                            rs.getBoolean("own_site_published")
                    ));
        });
        return map;
    }

    public List<GroupVariant> variants(long company, List<Group> groups) {
        return variants(company, groups, false, null);
    }

    public List<GroupVariant> variants(long company, List<Group> groups, boolean activeOnly, Long supplierId) {
        if (groups.isEmpty()) {
            return List.of();
        }
        Long[] ids = groups.stream().map(Group::id).toArray(Long[]::new);
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    with page_variants as materialized (
                        select * from catalog_variants where product_id = any (?)
                    )
                    select v.product_id, v.id, v.external_code,
                           case when cv.simple then coalesce(cp.display_reference, p.reference)
                                when cv.edited then coalesce(cv.display_reference, cp.display_reference, p.reference)
                                else v.reference end as reference,
                           case when cv.simple or v.external_code is null then coalesce(nullif(btrim(cp.display_name), ''), nullif(btrim(p.shared_name), ''), p.name, v.name)
                                else v.name end as name, v.description,
                           case when cv.edited then cv.color else v.primary_color end as primary_color,
                           v.secondary_color, v.source_category,
                           case when cv.simple and coalesce(cp.image_urls, p.image_urls) is not null then coalesce(cp.image_urls, p.image_urls)->>0
                                when coalesce(cv.image_urls, v.image_urls) is null then v.image_url else coalesce(cv.image_urls, v.image_urls)->>0 end as image_url,
                           case when cv.simple and coalesce(cp.image_urls, p.image_urls) is not null then array(select jsonb_array_elements_text(coalesce(cp.image_urls, p.image_urls)))
                                when coalesce(cv.image_urls, v.image_urls) is null and v.image_url is not null then array[v.image_url]
                                else array(select jsonb_array_elements_text(coalesce(cv.image_urls, v.image_urls))) end as images, cv.size,
                           v.height, v.width, v.depth, v.weight_grams, v.active,
                           cv.source_price, cp.sale_price, cv.confirmation_status, cv.simple,
                           s.name as supplier_name, cv.commercial_name, v.reference as source_reference,
                           v.image_url as supplier_image,
                           false as linked_option,
                           """ + STOCK_QUANTITY + """
                           as stock_quantity,
                           case when cv.confirmation_status = 'UNCONFIRMED' and cv.source_stock is not null
                                then greatest(cv.source_stock, 0)
                                end as last_known_stock
                    from page_variants v
                    join lateral (
                        select * from catalog_company_variants cv
                        where cv.variant_id = v.id and cv.company_id = ?
                        offset 0
                    ) cv on true
                    join lateral (
                        select * from catalog_products p where p.id = v.product_id
                        offset 0
                    ) p on true
                    join lateral (
                        select * from catalog_company_products cp
                        where cp.product_id = v.product_id and cp.company_id = ?
                        offset 0
                    ) cp on true
                    left join suppliers s on s.id = cp.supplier_id and s.company_id = cv.company_id
                    """ + " where not cv.hidden" + (activeOnly ? " and v.active" : "")
                    + (supplierId != null ? " and s.id = ?" : "") + """
                     order by v.product_id, v.external_code nulls last, v.id
                    """);
            statement.setArray(1, connection.createArrayOf("bigint", ids));
            statement.setLong(2, company);
            statement.setLong(3, company);
            if (supplierId != null) {
                statement.setLong(4, supplierId);
            }
            return statement;
        }, (rs, row) -> {
            Long stock = rs.getObject("stock_quantity", Long.class);
            var variant = new Variant(rs.getLong("id"), rs.getString("external_code"),
                    rs.getString("reference"), rs.getString("name"), rs.getString("description"),
                    rs.getString("primary_color"), rs.getString("secondary_color"),
                    rs.getString("source_category"),
                    rs.getString("image_url"), imageUrls(rs), rs.getString("size"), rs.getBigDecimal("height"), rs.getBigDecimal("width"),
                    rs.getBigDecimal("depth"), rs.getBigDecimal("weight_grams"), rs.getBoolean("active"), rs.getBigDecimal("source_price"),
                    rs.getBigDecimal("sale_price"), stock, rs.getObject("last_known_stock", Long.class), stock == null ? null : stock > 0,
                    rs.getString("confirmation_status"), rs.getString("supplier_name"), rs.getBoolean("simple"),
                    rs.getString("commercial_name"), rs.getString("source_reference"),
                    rs.getString("supplier_image"), rs.getBoolean("linked_option"));
            return new GroupVariant(rs.getLong("product_id"), variant);
        });
    }

    private Filter filter(long company, String query, String source, Boolean priced,
                          boolean activeOnly, Long supplierId, Long categoryId) {
        var conditions = new ArrayList<String>();
        var arguments = new ArrayList<Object>();
        conditions.add("""
                ((p.source = 'MANUAL' and ((p.owner_company_id = ? and (p.sharing_scope = 'EXCLUSIVE' or cp.active = true))
                  or (cp.active = true and exists (
                      select 1 from catalog_product_shares s
                      where s.product_id = p.id and s.company_id = ? and s.active = true
                  ))))
                 or (p.source = 'XBZ' and cp.active = true and vv.product_id is not null))
                """);
        arguments.add(company);
        arguments.add(company);
        if (activeOnly) {
            conditions.add("p.active and cp.active");
            conditions.add("coalesce(vv.has_active, false)");
        }
        if (supplierId != null) {
            conditions.add("vv.product_id is not null");
            conditions.add("""
                    cp.supplier_id = ? and exists (
                        select 1 from suppliers s where s.id = cp.supplier_id and s.company_id = cp.company_id
                    )
                    """);
            arguments.add(supplierId);
        }
        if (query != null && !query.isBlank()) {
            conditions.add("""
                    (strpos(lower(""" + PRODUCT_NAME + """
                    ), lower(?)) > 0
                     or strpos(lower(coalesce(cp.display_reference, p.reference)), lower(?)) > 0
                     or exists (select 1 from catalog_variants sv
                                join catalog_company_variants scv on scv.variant_id = sv.id
                                    and scv.company_id = ?
                                where sv.product_id = p.id and not scv.hidden and (strpos(lower(sv.name), lower(?)) > 0
                                   or strpos(lower(coalesce(scv.display_reference, sv.reference)), lower(?)) > 0
                                   or sv.external_code = ?)))
                    """);
            arguments.add(query);
            arguments.add(query);
            arguments.add(company);
            arguments.add(query);
            arguments.add(query);
            arguments.add(query);
        }
        if (source != null && !source.isBlank()) {
            conditions.add("p.source = ?");
            arguments.add(source);
        }
        if (categoryId != null) {
            conditions.add("c.id = ?");
            arguments.add(categoryId);
        }
        if (priced != null) {
            conditions.add("(cp.sale_price is not null) = ?");
            arguments.add(priced);
        }
        return new Filter(" where " + String.join(" and ", conditions), arguments);
    }

    private List<Object> arguments(long company, List<Object> filterArguments) {
        var arguments = new ArrayList<Object>();
        arguments.add(company);
        arguments.add(company);
        arguments.addAll(filterArguments);
        return arguments;
    }

    private static List<String> imageUrls(java.sql.ResultSet rs) throws java.sql.SQLException {
        var images = rs.getArray("images");
        return images == null ? null : List.of((String[]) images.getArray());
    }

    private record Filter(String sql, List<Object> arguments) {}
}
