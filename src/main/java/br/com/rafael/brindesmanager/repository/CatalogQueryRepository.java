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

@Repository
@RequiredArgsConstructor
public class CatalogQueryRepository {

    public record Group(Long id, String source, String reference, String name, String description,
                        Boolean active, Long categoryId, String categoryName,
                        BigDecimal marginPercent) {}

    public record Variant(Long id, @JsonIgnore String externalCode, String reference, String name, String description,
                          String primaryColor, String secondaryColor, String sourceCategory,
                          String imageUrl, BigDecimal height, BigDecimal width,
                          BigDecimal depth, Boolean active, BigDecimal sourcePrice, BigDecimal salePrice,
                          Long stockQuantity, Boolean available, String confirmationStatus, String supplierName) {}

    public record GroupVariant(Long productId, Variant variant) {}
    public record GroupPage(long total, List<Group> groups, Summary lastSync) {}
    private record PageRow(long total, Group group, Summary lastSync) {}

    private static final String FROM = """
            from catalog_products p
            join catalog_company_products cp on cp.product_id = p.id and cp.company_id = ?
            left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id
            """;

    private final JdbcTemplate jdbc;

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
        var filter = filter(company, query, source, priced, activeOnly, supplierId, categoryId);
        List<Object> args = arguments(company, filter.arguments());
        args.add(size);
        args.add(offset);
        args.add(company);
        var rows = jdbc.query("""
                with matching as (
                    select p.id, p.source, p.reference, coalesce(p.name, p.reference) as display_name,
                           p.description, p.active, c.id as category_id, c.name as category_name,
                           cp.margin_percent
                """ + FROM + filter.sql() + """
                ), page as (
                    select * from matching
                    order by lower(display_name), reference, id limit ? offset ?
                ), sync as materialized (
                """ + XbzCatalogSyncRepository.SUMMARY_SQL + """
                )
                select totals.total, page.*, sync.*
                from (select count(*) as total from matching) totals
                left join page on true
                left join sync on true
                order by lower(page.display_name), page.reference, page.id
                """, (rs, row) -> {
            Long id = rs.getObject("id", Long.class);
            Group group = id == null ? null : new Group(id, rs.getString("source"),
                    rs.getString("reference"), rs.getString("display_name"), rs.getString("description"),
                    rs.getBoolean("active"), rs.getObject("category_id", Long.class), rs.getString("category_name"),
                    rs.getBigDecimal("margin_percent"));
            return new PageRow(rs.getLong("total"), group, XbzCatalogSyncRepository.readSummary(rs));
        }, args.toArray());
        return new GroupPage(rows.getFirst().total(), rows.stream().map(PageRow::group)
                .filter(Objects::nonNull).toList(), rows.getFirst().lastSync());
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
                    select v.product_id, v.id, v.external_code, v.reference, v.name, v.description, v.primary_color,
                           v.secondary_color, v.source_category, v.image_url,
                           v.height, v.width, v.depth, v.active,
                           cv.source_price, cv.sale_price, cv.confirmation_status,
                           s.name as supplier_name,
                           case when cv.confirmation_status = 'CONFIRMED_ABSENT' then 0
                                when cv.confirmation_status = 'PRESENT' and cv.stock_reported_in_latest
                                then greatest(cv.source_stock, 0) end as stock_quantity
                    from page_variants v
                    join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = ?
                    left join suppliers s on s.id = cv.supplier_id and s.company_id = cv.company_id
                    """ + (activeOnly ? " where v.active" : " where true")
                    + (supplierId != null ? " and s.id = ?" : "") + """
                     order by v.product_id, v.external_code nulls last, v.reference nulls last, v.id
                    """);
            statement.setArray(1, connection.createArrayOf("bigint", ids));
            statement.setLong(2, company);
            if (supplierId != null) {
                statement.setLong(3, supplierId);
            }
            return statement;
        }, (rs, row) -> {
            Long stock = rs.getObject("stock_quantity", Long.class);
            var variant = new Variant(rs.getLong("id"), rs.getString("external_code"),
                    rs.getString("reference"), rs.getString("name"), rs.getString("description"),
                    rs.getString("primary_color"), rs.getString("secondary_color"),
                    rs.getString("source_category"),
                    rs.getString("image_url"), rs.getBigDecimal("height"), rs.getBigDecimal("width"),
                    rs.getBigDecimal("depth"), rs.getBoolean("active"), rs.getBigDecimal("source_price"),
                    rs.getBigDecimal("sale_price"), stock, stock == null ? null : stock > 0,
                    rs.getString("confirmation_status"), rs.getString("supplier_name"));
            return new GroupVariant(rs.getLong("product_id"), variant);
        });
    }

    private Filter filter(long company, String query, String source, Boolean priced,
                          boolean activeOnly, Long supplierId, Long categoryId) {
        var conditions = new ArrayList<String>();
        var arguments = new ArrayList<Object>();
        conditions.add("""
                ((p.source = 'MANUAL' and p.owner_company_id = cp.company_id)
                 or (p.source = 'XBZ' and p.id in (
                     select visible.product_id from catalog_variants visible
                     join catalog_company_variants commercial on commercial.variant_id = visible.id
                     where commercial.company_id = ?
                 )))
                """);
        arguments.add(company);
        if (activeOnly) {
            conditions.add("p.active");
        }
        if (activeOnly || supplierId != null) {
            conditions.add("""
                    exists (select 1 from catalog_variants v
                            join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                            where v.product_id = p.id
                    """ + (activeOnly ? " and v.active" : "") + (supplierId != null ? """
                             and cv.supplier_id in (select s.id from suppliers s where s.id = ?
                                                    and s.company_id = cp.company_id)
                            """ : "") + ")");
            if (supplierId != null) {
                arguments.add(supplierId);
            }
        }
        if (query != null && !query.isBlank()) {
            conditions.add("""
                    (strpos(lower(coalesce(p.name, p.reference)), lower(?)) > 0
                     or strpos(lower(p.reference), lower(?)) > 0
                     or p.id in (select sv.product_id from catalog_variants sv
                                join catalog_company_variants scv on scv.variant_id = sv.id
                                    and scv.company_id = ?
                                where strpos(lower(sv.name), lower(?)) > 0
                                   or strpos(lower(sv.reference), lower(?)) > 0 or sv.external_code = ?))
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
            conditions.add("""
                    (p.id in (
                        select v.product_id from catalog_company_variants cv
                        join catalog_variants v on v.id = cv.variant_id
                        where cv.company_id = ? and cv.sale_price is not null
                    )) = ?
                    """);
            arguments.add(company);
            arguments.add(priced);
        }
        return new Filter(" where " + String.join(" and ", conditions), arguments);
    }

    private List<Object> arguments(long company, List<Object> filterArguments) {
        var arguments = new ArrayList<Object>();
        arguments.add(company);
        arguments.addAll(filterArguments);
        return arguments;
    }

    private record Filter(String sql, List<Object> arguments) {}
}
