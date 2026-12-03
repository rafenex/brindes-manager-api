package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.CatalogVariant;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CatalogPricingService {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal PRICE_LIMIT = BigDecimal.TEN.pow(16);
    private final JdbcTemplate jdbc;

    public record Request(String version, BigDecimal markupPercent, Long variantId, BigDecimal salePrice) {}
    public record Variant(long id, String name, String reference, BigDecimal sourcePrice, BigDecimal salePrice) {}
    public record Pricing(String version, BigDecimal markupPercent, List<Variant> variants) {}
    private record Row(BigDecimal margin, Variant variant) {}

    @Transactional(readOnly = true)
    public Pricing read(long company, long group) {
        return read(company, group, false);
    }

    @Transactional(readOnly = true)
    public Pricing preview(long company, long group, Request request) {
        return calculate(read(company, group, false), request);
    }

    @Transactional
    public Pricing save(long company, long group, Request request) {
        lockCompany(company);
        if (jdbc.queryForList("""
                select p.id from catalog_products p join catalog_company_products cp on cp.product_id = p.id
                where cp.company_id = ? and p.id = ? and p.source = 'XBZ' for update of p
                """, Long.class, company, group).isEmpty()) {
            throw new NotFoundException("Produto integrado não encontrado");
        }

        persist(company, group, calculate(read(company, group, true), request));
        return read(company, group, false);
    }

    void lockCompany(long company) {
        jdbc.update("""
                insert into catalog_syncs (company_id) values (?) on conflict (company_id) do nothing
                """, company);
        jdbc.queryForObject("select company_id from catalog_syncs where company_id = ? for update", Long.class, company);
    }

    void initializeFromOrder(long company, CatalogVariant variant, BigDecimal price) {
        if (!positive(price) || price.compareTo(PRICE_LIMIT) >= 0 || price.stripTrailingZeros().scale() > 2) {
            return;
        }
        if ("MANUAL".equals(variant.getProduct().getSource())) {
            jdbc.update("""
                    update catalog_company_products set sale_price = ?, updated_at = now()
                    where company_id = ? and product_id = ? and sale_price is null
                    """, price, company, variant.getProduct().getId());
            return;
        }

        long group = variant.getProduct().getId();
        Pricing current = read(company, group, false);
        if (current.markupPercent() != null || current.variants().stream().anyMatch(v -> v.salePrice() != null)) {
            return;
        }
        Pricing result;
        try {
            result = calculate(current, new Request(current.version(), null, variant.getId(), price));
        } catch (BusinessException ex) {
            // The order price remains valid when it cannot establish catalog pricing.
            return;
        }
        if (result.variants().stream().noneMatch(v -> v.salePrice() != null
                && v.salePrice().compareTo(PRICE_LIMIT) >= 0)) {
            persist(company, group, result);
        }
    }

    private void persist(long company, long group, Pricing result) {
        jdbc.update("""
                update catalog_company_products set markup_percent = ?, sale_price = ?, updated_at = now()
                where company_id = ? and product_id = ?
                """, result.markupPercent(), result.variants().getFirst().salePrice(), company, group);
    }

    @Transactional
    public boolean priceIfMissing(long company, long group, BigDecimal margin) {
        lockCompany(company);
        BigDecimal price = calculateIfUnpriced(read(company, group, true, true), margin);
        if (price == null) return false;
        return jdbc.update("""
                update catalog_company_products set markup_percent = ?, sale_price = ?, updated_at = now()
                where company_id = ? and product_id = ? and sale_price is null
                """, margin, price, company, group) == 1;
    }

    public BigDecimal previewUnpriced(long company, long group, BigDecimal margin) {
        return calculateIfUnpriced(read(company, group, false, true), margin);
    }

    private BigDecimal calculateIfUnpriced(Pricing current, BigDecimal margin) {
        if (current.variants().stream().anyMatch(variant -> variant.salePrice() != null)) return null;
        return calculate(current, new Request(current.version(), margin, null, null)).variants().getFirst().salePrice();
    }
    private Pricing read(long company, long group, boolean lock) {
        return read(company, group, lock, false);
    }

    private Pricing read(long company, long group, boolean lock, boolean allSources) {
        var rows = jdbc.query("""
                select cp.markup_percent, v.id, v.name,
                       coalesce(cv.display_reference, v.reference, p.reference) as reference, cv.source_price, cp.sale_price
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                join catalog_variants v on v.product_id = p.id
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                where cp.company_id = ? and p.id = ? and (? or p.source = 'XBZ') and not cv.hidden
                order by v.id
                """ + (lock ? " for update of v, cv" : ""), (rs, row) -> new Row(rs.getBigDecimal("markup_percent"),
                new Variant(rs.getLong("id"), rs.getString("name"),
                        rs.getString("reference"), rs.getBigDecimal("source_price"), rs.getBigDecimal("sale_price"))), company, group, allSources);
        if (rows.isEmpty()) {
            throw new NotFoundException("Produto integrado não encontrado");
        }
        var variants = rows.stream().map(Row::variant).toList();
        BigDecimal margin = rows.getFirst().margin();
        var snapshot = new StringBuilder().append(company).append('/').append(group).append('/').append(margin);
        variants.forEach(v -> snapshot.append('/').append(v.id()).append('/')
                .append(v.sourcePrice()).append('/').append(v.salePrice()));
        String version = UUID.nameUUIDFromBytes(snapshot.toString().getBytes(StandardCharsets.UTF_8)).toString();
        return new Pricing(version, margin, variants);
    }

    private Pricing calculate(Pricing current, Request request) {
        if (request.version() == null || request.version().isBlank()) {
            throw new BusinessException("Informe a versão da precificação");
        }
        if (!current.version().equals(request.version())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Revise a precificação com os dados atualizados");
        }
        boolean byMarkup = request.markupPercent() != null;
        boolean byPrice = request.variantId() != null && request.salePrice() != null;
        if ((byMarkup && (request.variantId() != null || request.salePrice() != null)) || (!byMarkup && !byPrice)) {
            throw new BusinessException("Informe o acréscimo ou o preço de venda de uma variação");
        }
        if (current.variants().stream().noneMatch(v -> positive(v.sourcePrice()))) {
            throw new BusinessException("Nenhuma variação tem preço de origem positivo");
        }

        BigDecimal origin = current.variants().stream().map(Variant::sourcePrice)
                .filter(CatalogPricingService::positive).max(BigDecimal::compareTo).orElseThrow();
        BigDecimal price = request.salePrice();
        if (byPrice && (current.variants().stream().noneMatch(v -> v.id() == request.variantId())
                || price.compareTo(origin) < 0 || price.compareTo(PRICE_LIMIT) >= 0
                || price.stripTrailingZeros().scale() > 2)) {
            throw new BusinessException("Informe um preço de venda válido, com centavos e igual ou superior ao maior custo");
        }
        BigDecimal markup = byMarkup ? request.markupPercent()
                : calculateMarkup(origin, price);
        if (byMarkup) validateMarkup(markup);
        BigDecimal salePrice = byPrice ? price
                : origin.multiply(BigDecimal.ONE.add(markup.movePointLeft(2))).setScale(2, RoundingMode.HALF_UP);
        if (salePrice.compareTo(PRICE_LIMIT) >= 0) {
            throw new BusinessException("Preço de venda acima do limite");
        }
        var variants = current.variants().stream()
                .map(v -> new Variant(v.id(), v.name(), v.reference(), v.sourcePrice(), salePrice))
                .toList();
        return new Pricing(current.version(), markup, variants);
    }

    static void validateMarkup(BigDecimal markup) {
        if (markup == null || markup.signum() < 0 || markup.stripTrailingZeros().scale() > 4) {
            throw new BusinessException("Informe um acréscimo não negativo com até quatro casas decimais.");
        }
    }
    static BigDecimal calculateMarkup(BigDecimal origin, BigDecimal salePrice) {
        if (!positive(origin) || salePrice == null || salePrice.signum() < 0) {
            return null;
        }
        return salePrice.subtract(origin).multiply(HUNDRED).divide(origin, 4, RoundingMode.HALF_UP);
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
