package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.CatalogVariant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface CatalogVariantRepository extends JpaRepository<CatalogVariant, Long> {
    @Query(value = """
            select v.* from catalog_variants v
            join catalog_products p on p.id = v.product_id
            join catalog_company_products cp on cp.product_id = p.id and cp.company_id = :company
            join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
            where v.id = :id and (p.source = 'XBZ' or p.owner_company_id = :company)
                and (not :activeOnly or (p.active and v.active))
            """, nativeQuery = true)
    Optional<CatalogVariant> findForOrder(long company, long id, boolean activeOnly);
}
