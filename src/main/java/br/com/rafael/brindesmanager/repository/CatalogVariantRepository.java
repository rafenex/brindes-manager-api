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
                and (not :activeOnly or (p.active and v.active and not cv.hidden))
            """, nativeQuery = true)
    Optional<CatalogVariant> findForOrder(long company, long id, boolean activeOnly);

    interface OrderLabel {
        String getReference();
        String getName();
    }

    @Query(value = """
            select case when cv.simple or cv.edited then coalesce(cv.display_reference, cp.display_reference, p.reference)
                        else v.reference end as reference,
                   case when cv.simple or v.external_code is null then coalesce(cp.display_name, p.name, v.name, p.reference)
                        else coalesce(v.name, cp.display_name, p.name, p.reference) end as name
            from catalog_company_variants cv join catalog_variants v on v.id = cv.variant_id
            join catalog_products p on p.id = v.product_id
            join catalog_company_products cp on cp.product_id = p.id and cp.company_id = cv.company_id
            where cv.company_id = :company and v.id = :id
            """, nativeQuery = true)
    OrderLabel orderLabel(long company, long id);
}
