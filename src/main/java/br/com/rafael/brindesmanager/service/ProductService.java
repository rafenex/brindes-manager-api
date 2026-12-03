package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.dto.request.ProductRequest;
import br.com.rafael.brindesmanager.dto.response.ProductDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ManualProductService manualProducts;
    private final CurrentUserService currentUser;
    private final CategoryService categories;
    private final JdbcTemplate jdbc;

    private static final String XBZ_PRODUCT = """
            from catalog_variants v
            join catalog_products p on p.id = v.product_id and p.source = 'XBZ'
            join catalog_company_variants cv on cv.variant_id = v.id and not cv.hidden
            """;

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        return manualProducts.create(request);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll(Long categoryId) {
        return manualProducts.findAll(categoryId);
    }

    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        long company = currentUser.getCurrentCompanyId();
        var products = jdbc.query("""
                select v.id, coalesce(v.reference, p.reference) as reference,
                       coalesce(v.name, p.name, p.reference) as name,
                       v.description, cv.source_price, p.active, c.id as category_id, cp.supplier_id,
                       c.name as category_name, p.created_at::timestamp, p.updated_at::timestamp
                """ + XBZ_PRODUCT + """
                join catalog_company_products cp on cp.product_id = p.id and cp.company_id = cv.company_id
                left join categories c on c.id = cp.category_id and c.company_id = cp.company_id
                where cv.company_id = ? and v.id = ?
                """, (rs, row) -> new ProductResponse(rs.getLong("id"), rs.getString("reference"),
                rs.getString("name"), rs.getString("description"), rs.getBigDecimal("source_price"),
                rs.getBoolean("active"), rs.getObject("category_id", Long.class), rs.getString("category_name"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class),
                "XBZ", rs.getLong("supplier_id")), company, id);
        return products.isEmpty() ? manualProducts.findById(id) : products.getFirst();
    }

    @Transactional
    public void updateXbzCategory(long variantId, Long categoryId) {
        long company = currentUser.getCurrentCompanyId();
        if (categoryId != null) {
            categories.lockActiveCategory(categoryId);
        }
        int updated = jdbc.update("""
                update catalog_company_products cp
                set category_id = ?, category_overridden = true, updated_at = now()
                where cp.company_id = ? and cp.product_id = (
                    select p.id
                """ + XBZ_PRODUCT + """
                    where cv.company_id = cp.company_id and v.id = ?
                )
                """, categoryId, company, variantId);
        if (updated == 0) {
            throw new NotFoundException("Produto não encontrado");
        }
    }

    @Transactional
    public ProductResponse update(Long id, ProductRequest request) {
        return manualProducts.update(id, request);
    }

    @Transactional
    public void delete(Long id) {
        manualProducts.delete(id);
    }

    @Transactional(readOnly = true)
    public List<ProductDropdownResponse> findAllDropdown() {
        return manualProducts.findAllDropdown();
    }
}
