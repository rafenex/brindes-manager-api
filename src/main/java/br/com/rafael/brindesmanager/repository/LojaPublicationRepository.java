package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.exception.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

@Repository
@RequiredArgsConstructor
public class LojaPublicationRepository {
    public record Product(CatalogQueryRepository.Group group, Long importedId, boolean editedDescription) {}
    public record SeoData(String title, String description, String slug,
                          boolean titleCustom, boolean descriptionCustom, boolean slugCustom) {}
    public record Link(Long externalId, String pendingSku) {}
    public record ImageLink(Long externalId, int position) {}
    public record Status(String state, String error, boolean canWithdraw, List<String> warnings) {
        public Status(String state, String error, boolean canWithdraw) {
            this(state, error, canWithdraw, List.of());
        }
    }

    private final JdbcTemplate jdbc;

    public <T> T exclusively(long company, Function<Runnable, T> action) {
        UUID attempt = UUID.randomUUID();
        int acquired = jdbc.update("""
                insert into loja_publication_locks (company_id, attempt_id, expires_at)
                values (?, ?, clock_timestamp() + interval '2 minutes')
                on conflict (company_id) do update set attempt_id = excluded.attempt_id, expires_at = excluded.expires_at
                where loja_publication_locks.expires_at <= clock_timestamp()
                """, company, attempt);
        if (acquired == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma publicação em andamento nesta empresa.");
        }
        try {
            return action.apply(() -> renew(company, attempt));
        } finally {
            jdbc.update("delete from loja_publication_locks where company_id = ? and attempt_id = ?", company, attempt);
        }
    }

    private void renew(long company, UUID attempt) {
        int updated = jdbc.update("""
                update loja_publication_locks set expires_at = clock_timestamp() + interval '2 minutes'
                where company_id = ? and attempt_id = ? and expires_at > clock_timestamp()
                """, company, attempt);
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tentativa de publicação expirou. Tente novamente.");
        }
    }

    public Product product(long company, long id) {
        return jdbc.query("""
                select p.id, p.source, p.active, p.loja_integrada_id,
                    coalesce(cp.display_reference, p.reference) as reference,
                    coalesce(cp.display_name, p.name, p.reference) as name,
                    """ + CatalogQueryRepository.PRODUCT_DESCRIPTION + """
                    as description, nullif(btrim(cp.display_description), '') is not null as edited_description,
                    cp.sale_price, cp.markup_percent, c.id as category_id, c.name as category_name, c.active as category_active,
                    array(select jsonb_array_elements_text(cp.image_urls)) as images
                from catalog_company_products cp join catalog_products p on p.id = cp.product_id
                left join categories c on c.company_id = cp.company_id and c.id = coalesce(cp.category_id, p.category_id)
                where cp.company_id = ? and p.id = ? and (p.owner_company_id is null or p.owner_company_id = cp.company_id)
                """, (row, index) -> {
            var images = row.getArray("images");
            var group = new CatalogQueryRepository.Group(row.getLong("id"), row.getString("source"), row.getString("reference"),
                    row.getString("name"), row.getString("description"), row.getBoolean("active"),
                    row.getObject("category_id", Long.class), row.getString("category_name"), row.getBigDecimal("markup_percent"),
                    images == null ? List.of() : List.of((String[]) images.getArray()),
                    row.getBoolean("category_active"), row.getBigDecimal("sale_price"));
            return new Product(group, row.getObject("loja_integrada_id", Long.class), row.getBoolean("edited_description"));
        }, company, id).stream().findFirst().orElseThrow(() -> new NotFoundException("Produto não encontrado"));
    }

    public Long importedVariant(long company, long variant) {
        return jdbc.queryForObject("""
                select loja_integrada_id from catalog_variants where owner_company_id = ? and id = ?
                """, Long.class, company, variant);
    }

    public void begin(long company, long product) {
        jdbc.update("""
                update loja_publication_variants var set completed_fingerprint = null
                from loja_publications publication
                where var.company_id = publication.company_id and var.product_id = publication.product_id
                  and publication.company_id = ? and publication.product_id = ?
                  and publication.status is distinct from 'FAILED' and var.completed_fingerprint is not null
                """, company, product);
        jdbc.update("""
                insert into loja_publications (company_id, product_id, attempted_at)
                values (?, ?, clock_timestamp())
                on conflict (company_id, product_id) do update set attempted_at = excluded.attempted_at
                """, company, product);
    }

    public Link link(long company, long product, Long variant) {
        var links = variant == null
                ? jdbc.query("select external_id, pending_sku from loja_publications where company_id = ? and product_id = ?",
                    LojaPublicationRepository::linkRow, company, product)
                : jdbc.query("""
                    select external_id, pending_sku from loja_publication_variants
                    where company_id = ? and product_id = ? and variant_id = ?
                    """, LojaPublicationRepository::linkRow, company, product, variant);
        return links.stream().findFirst().orElse(new Link(null, null));
    }

    private static Link linkRow(ResultSet row, int index) throws SQLException {
        return new Link(row.getObject(1, Long.class), row.getString(2));
    }

    public void link(long company, long product, Long variant, Long external, String pending) {
        if (variant == null) {
            jdbc.update("""
                    update loja_publications set external_id = ?, pending_sku = ? where company_id = ? and product_id = ?
                    """, external, pending, company, product);
        } else {
            jdbc.update("""
                    insert into loja_publication_variants (company_id, product_id, variant_id, external_id, pending_sku)
                    values (?, ?, ?, ?, ?) on conflict (company_id, product_id, variant_id) do update
                    set external_id = excluded.external_id, pending_sku = excluded.pending_sku
                    """, company, product, variant, external, pending);
        }
    }

    public boolean variantCompleted(long company, long product, long variant, String fingerprint) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from loja_publication_variants
                where company_id = ? and product_id = ? and variant_id = ? and completed_fingerprint = ?)
                """, Boolean.class, company, product, variant, fingerprint));
    }

    public void completeVariant(long company, long product, long variant, String fingerprint) {
        jdbc.update("""
                update loja_publication_variants set completed_fingerprint = ?
                where company_id = ? and product_id = ? and variant_id = ?
                """, fingerprint, company, product, variant);
    }

    public void clearLinks(long company, long product) {
        jdbc.update("""
                update loja_publications set external_id = null, pending_sku = null
                where company_id = ? and product_id = ?
                """, company, product);
        jdbc.update("""
                delete from loja_publication_variants where company_id = ? and product_id = ?
                """, company, product);
        jdbc.update("""
                delete from loja_publication_images where company_id = ? and product_id = ?
                """, company, product);
    }

    public void clearVariantLink(long company, long product, long variant) {
        jdbc.update("""
                delete from loja_publication_variants where company_id = ? and product_id = ? and variant_id = ?
                """, company, product, variant);
    }

    public List<Long> obsoleteVariants(long company, long product, List<Long> current) {
        return jdbc.query("""
                select variant_id, external_id from loja_publication_variants
                where company_id = ? and product_id = ? and external_id is not null
                union
                select v.id, v.loja_integrada_id
                from catalog_variants v join catalog_company_variants cv on cv.variant_id = v.id
                where v.owner_company_id = ? and cv.company_id = v.owner_company_id and v.product_id = ?
                  and v.loja_integrada_id is not null
                """, (row, index) -> Map.entry(row.getLong(1), row.getLong(2)), company, product, company, product)
                .stream().filter(link -> !current.contains(link.getKey())).map(Map.Entry::getValue).distinct().toList();
    }

    public void category(long company, long category, long external) {
        jdbc.update("""
                insert into loja_publication_categories (company_id, category_id, external_id)
                values (?, ?, ?) on conflict (company_id, category_id) do update set external_id = excluded.external_id
                """, company, category, external);
    }

    public ImageLink image(long company, long product, long remote, String url) {
        return jdbc.query("""
                select external_id, position from loja_publication_images
                where company_id = ? and product_id = ? and remote_product_id = ? and url = ?
                """, (row, index) -> new ImageLink(row.getObject(1, Long.class), row.getInt(2)), company, product, remote, url)
                .stream().findFirst().orElse(null);
    }

    public int imagePosition(long company, long product, long remote) {
        return jdbc.queryForObject("""
                select coalesce(max(position) + 1, 0) from loja_publication_images
                where company_id = ? and product_id = ? and remote_product_id = ?
                """, Integer.class, company, product, remote);
    }

    public void image(long company, long product, long remote, String url, int position, Long external) {
        jdbc.update("""
                insert into loja_publication_images (company_id, product_id, remote_product_id, url, position, external_id)
                values (?, ?, ?, ?, ?, ?) on conflict (company_id, product_id, remote_product_id, url) do update
                set external_id = excluded.external_id, position = excluded.position
                """, company, product, remote, url, position, external);
    }

    public void finish(long company, long product, String status, String error) {
        jdbc.update("""
                update loja_publications set status = ?, error = ?,
                    published_at = case when ? = 'PUBLISHED' then clock_timestamp() else published_at end
                where company_id = ? and product_id = ?
                """, status, error, status, company, product);
    }

    public boolean wasPublished(long company, long product) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from loja_publications where company_id = ? and product_id = ? and published_at is not null)
                """, Boolean.class, company, product));
    }

    public SeoData readSeo(long company, long product) {
        return jdbc.query("""
                select seo_title, seo_description, seo_slug,
                       seo_title_custom, seo_description_custom, seo_slug_custom
                from catalog_company_products
                where company_id = ? and product_id = ?
                """, (row, index) -> new SeoData(
                row.getString("seo_title"),
                row.getString("seo_description"),
                row.getString("seo_slug"),
                row.getBoolean("seo_title_custom"),
                row.getBoolean("seo_description_custom"),
                row.getBoolean("seo_slug_custom")
        ), company, product).stream().findFirst().orElse(new SeoData(null, null, null, false, false, false));
    }

    public void saveMissingSeo(long company, long product, String title, String description, String slug, boolean allowSlugUpdate) {
        jdbc.update("""
                update catalog_company_products
                set seo_title = coalesce(seo_title, ?),
                    seo_description = coalesce(seo_description, ?),
                    seo_slug = case when ? then coalesce(seo_slug, ?) else seo_slug end,
                    updated_at = now()
                where company_id = ? and product_id = ?
                  and (seo_title is null or seo_description is null or (? and seo_slug is null))
                """, title, description, allowSlugUpdate, slug, company, product, allowSlugUpdate);
    }

    public void preservePublishedSlug(long company, long product, String remoteSlug) {
        if (remoteSlug == null || remoteSlug.isBlank()) {
            return;
        }
        jdbc.update("""
                update catalog_company_products
                set seo_slug = ?, updated_at = now()
                where company_id = ? and product_id = ? and seo_slug is distinct from ?
                """, remoteSlug, company, product, remoteSlug);
    }

    public Map<Long, Status> statuses(long company, List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select product_id, status, error, published_at is not null and status <> 'WITHDRAWN' from loja_publications
                    where company_id = ? and product_id = any (?) and status is not null
                    """);
            statement.setLong(1, company);
            statement.setArray(2, connection.createArrayOf("bigint", ids.toArray()));
            return statement;
        }, rows -> {
            var result = new HashMap<Long, Status>();
            while (rows.next()) result.put(rows.getLong(1), new Status(rows.getString(2), rows.getString(3), rows.getBoolean(4)));
            return result;
        });
    }
}
