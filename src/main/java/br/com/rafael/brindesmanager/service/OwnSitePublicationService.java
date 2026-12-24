package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class OwnSitePublicationService {

    public record PublishRequest(BigDecimal salePrice, Boolean updatePrice) {}

    public record Response(Long productId, boolean ownSitePublished, Instant ownSitePublishedAt) {}

    private record Target(long productId, boolean active) {}

    private final JdbcTemplate jdbc;

    @Transactional
    public Response publish(long companyId, long productId) {
        return publish(companyId, productId, null);
    }

    @Transactional
    public Response publish(long companyId, long productId, PublishRequest request) {
        Target target = loadTarget(companyId, productId);
        if (!target.active()) {
            throw new BusinessException("Apenas produtos ativos podem ser publicados no site próprio");
        }
        Timestamp publishedAt;
        if (request != null && Boolean.TRUE.equals(request.updatePrice())) {
            BigDecimal salePrice = request.salePrice();
            if (salePrice != null && salePrice.signum() < 0) {
                throw new BusinessException("O preço de venda não pode ser negativo");
            }
            publishedAt = jdbc.queryForObject("""
                    update catalog_company_products
                    set sale_price = ?,
                        markup_percent = case when ?::numeric is null then null else markup_percent end,
                        own_site_published = true,
                        own_site_published_at = coalesce(own_site_published_at, now()),
                        updated_at = now()
                    where company_id = ? and product_id = ?
                    returning own_site_published_at
                    """, Timestamp.class, salePrice, salePrice, companyId, productId);
        } else {
            publishedAt = jdbc.queryForObject("""
                    update catalog_company_products
                    set own_site_published = true,
                        own_site_published_at = coalesce(own_site_published_at, now()),
                        updated_at = now()
                    where company_id = ? and product_id = ?
                    returning own_site_published_at
                    """, Timestamp.class, companyId, productId);
        }
        return new Response(productId, true, publishedAt == null ? null : publishedAt.toInstant());
    }

    @Transactional
    public Response withdraw(long companyId, long productId) {
        loadTarget(companyId, productId);
        jdbc.update("""
                update catalog_company_products
                set own_site_published = false,
                    own_site_published_at = null,
                    updated_at = now()
                where company_id = ? and product_id = ?
                """, companyId, productId);
        return new Response(productId, false, null);
    }

    private Target loadTarget(long companyId, long productId) {
        return jdbc.query("""
                select p.id, (p.active and cp.active) as active
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                where cp.company_id = ? and cp.product_id = ? and cp.active = true
                  and (p.owner_company_id is null or p.owner_company_id = cp.company_id or exists (
                      select 1 from catalog_product_shares s
                      where s.product_id = p.id and s.company_id = cp.company_id and s.active = true
                  ))
                """, (rs, row) -> new Target(rs.getLong("id"), rs.getBoolean("active")), companyId, productId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Produto não encontrado"));
    }
}
