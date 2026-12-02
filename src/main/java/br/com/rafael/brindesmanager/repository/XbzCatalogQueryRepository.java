package br.com.rafael.brindesmanager.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class XbzCatalogQueryRepository {
    private static final String MATCHED_GROUPS = """
            from xbz_catalog_product p
            where exists (
                select 1 from xbz_catalog_variant v
                join xbz_company_variant c on c.codigo_xbz = v.codigo_xbz
                where c.company_id = ? and v.codigo_amigavel = p.codigo_amigavel
                and (? = '' or strpos(lower(p.codigo_amigavel), lower(?)) > 0
                    or strpos(lower(p.name), lower(?)) > 0 or strpos(lower(v.name), lower(?)) > 0
                    or v.codigo_xbz = ?)
            )
            """;

    public record Group(String codigoAmigavel, String name) {}

    public record Variant(String codigoXbz, String name, String description, String primaryColor,
                          String secondaryColor, String category, String subcategory, String imageUrl,
                          BigDecimal height, BigDecimal width, BigDecimal depth, String confirmationStatus,
                          Boolean available, Long stockQuantity, BigDecimal sourcePrice) {}

    public record GroupVariant(String reference, Variant variant) {}

    private final JdbcTemplate jdbc;

    public long count(long company, String query) {
        return jdbc.queryForObject("select count(*) " + MATCHED_GROUPS, Long.class,
                company, query, query, query, query, query);
    }

    public List<Group> groups(long company, String query, int size, long offset) {
        return jdbc.query("""
                select p.codigo_amigavel, coalesce(p.name, p.codigo_amigavel) as display_name
                """ + MATCHED_GROUPS + """
                order by lower(coalesce(p.name, p.codigo_amigavel)), p.codigo_amigavel limit ? offset ?
                """, (rs, row) -> new Group(rs.getString("codigo_amigavel"), rs.getString("display_name")),
                company, query, query, query, query, query, size, offset);
    }

    public List<GroupVariant> variants(long company, List<Group> groups) {
        if (groups.isEmpty()) return List.of();
        String[] references = groups.stream().map(Group::codigoAmigavel).toArray(String[]::new);
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select v.*, c.confirmation_status, c.source_price,
                       case when c.confirmation_status = 'CONFIRMED_ABSENT' then 0
                            when c.confirmation_status = 'PRESENT' and c.stock_reported_in_latest
                            then greatest(c.source_stock, 0) end as stock_quantity
                    from xbz_catalog_variant v join xbz_company_variant c on c.codigo_xbz = v.codigo_xbz
                    where c.company_id = ? and v.codigo_amigavel = any (?)
                    order by v.codigo_amigavel, v.codigo_xbz
                    """);
            statement.setLong(1, company);
            statement.setArray(2, connection.createArrayOf("text", references));
            return statement;
        }, (rs, row) -> {
            Long stock = rs.getObject("stock_quantity", Long.class);
            var variant = new Variant(rs.getString("codigo_xbz"), rs.getString("name"), rs.getString("description"),
                    rs.getString("primary_color"), rs.getString("secondary_color"), rs.getString("category"),
                    rs.getString("subcategory"), rs.getString("image_url"), rs.getBigDecimal("height"),
                    rs.getBigDecimal("width"), rs.getBigDecimal("depth"), rs.getString("confirmation_status"),
                    stock == null ? null : stock > 0, stock, rs.getBigDecimal("source_price"));
            return new GroupVariant(rs.getString("codigo_amigavel"), variant);
        });
    }
}
