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

    public record Request(String version, BigDecimal marginPercent, Long variantId, BigDecimal salePrice) {}
    public record Variant(long id, String name, String reference, BigDecimal sourcePrice, BigDecimal salePrice) {}
    public record Pricing(String version, BigDecimal marginPercent, List<Variant> variants) {}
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
                    update catalog_company_variants set sale_price = ?, updated_at = now()
                    where company_id = ? and variant_id = ? and sale_price is null
                    """, price, company, variant.getId());
            return;
        }

        long group = variant.getProduct().getId();
        Pricing current = read(company, group, false);
        if (current.marginPercent() != null || current.variants().stream().anyMatch(v -> v.salePrice() != null)) {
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
                update catalog_company_products set margin_percent = ?, updated_at = now()
                where company_id = ? and product_id = ?
                """, result.marginPercent(), company, group);
        jdbc.batchUpdate("""
                update catalog_company_variants set sale_price = ?, updated_at = now()
                where company_id = ? and variant_id = ?
                """, result.variants(), 500, (statement, variant) -> {
            statement.setBigDecimal(1, variant.salePrice());
            statement.setLong(2, company);
            statement.setLong(3, variant.id());
        });
    }

    private Pricing read(long company, long group, boolean lock) {
        var rows = jdbc.query("""
                select cp.margin_percent, v.id, v.name,
                       coalesce(v.reference, p.reference) as reference, cv.source_price, cv.sale_price
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                join catalog_variants v on v.product_id = p.id
                join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                where cp.company_id = ? and p.id = ? and p.source = 'XBZ'
                order by v.id
                """ + (lock ? " for update of v, cv" : ""), (rs, row) -> new Row(rs.getBigDecimal("margin_percent"),
                new Variant(rs.getLong("id"), rs.getString("name"),
                        rs.getString("reference"), rs.getBigDecimal("source_price"), rs.getBigDecimal("sale_price"))), company, group);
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
        boolean byMargin = request.marginPercent() != null;
        boolean byPrice = request.variantId() != null && request.salePrice() != null;
        if ((byMargin && (request.variantId() != null || request.salePrice() != null)) || (!byMargin && !byPrice)) {
            throw new BusinessException("Informe a margem ou o preço de venda de uma variação");
        }
        if (current.variants().stream().noneMatch(v -> positive(v.sourcePrice()))) {
            throw new BusinessException("Nenhuma variação tem preço de origem positivo");
        }

        BigDecimal margin = byMargin ? request.marginPercent() : deriveMargin(current, request);
        if (margin.signum() < 0 || margin.compareTo(HUNDRED) >= 0 || margin.stripTrailingZeros().scale() > 4) {
            throw new BusinessException("Informe uma margem entre 0 e 100%, com até quatro casas e abaixo de 100%");
        }

        var variants = current.variants().stream().map(variant -> {
            BigDecimal price = null;
            if (positive(variant.sourcePrice())) {
                price = byPrice && variant.id() == request.variantId() ? request.salePrice()
                        : variant.sourcePrice().multiply(HUNDRED).divide(HUNDRED.subtract(margin), 2, RoundingMode.HALF_UP);
            }
            return new Variant(variant.id(), variant.name(), variant.reference(), variant.sourcePrice(), price);
        }).toList();
        return new Pricing(current.version(), margin, variants);
    }

    private BigDecimal deriveMargin(Pricing current, Request request) {
        BigDecimal origin = current.variants().stream().filter(v -> v.id() == request.variantId())
                .map(Variant::sourcePrice).filter(CatalogPricingService::positive).findFirst()
                .orElseThrow(() -> new BusinessException("Escolha uma variação com preço de origem positivo"));
        BigDecimal price = request.salePrice();
        if (price.compareTo(origin) < 0 || price.compareTo(PRICE_LIMIT) >= 0 || price.stripTrailingZeros().scale() > 2) {
            throw new BusinessException("Informe um preço de venda válido, com centavos e igual ou superior à origem");
        }
        return price.subtract(origin).multiply(HUNDRED).divide(price, 4, RoundingMode.HALF_UP);
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
