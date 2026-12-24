package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.Category;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CategoryRepository extends JpaRepository<Category, Long> {

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM categories
                WHERE company_id = :companyId AND LOWER(BTRIM(name)) = LOWER(BTRIM(:name))
                  AND id <> :excludedId
            )
            """, nativeQuery = true)
    boolean existsByNormalizedName(@Param("companyId") Long companyId, @Param("name") String name,
                                   @Param("excludedId") long excludedId);

    Optional<Category> findByIdAndCompanyIdAndActiveTrue(Long id, Long companyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Category> findOneByIdAndCompanyIdAndActiveTrue(Long id, Long companyId);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM catalog_products
                WHERE owner_company_id = :companyId AND category_id = :categoryId
                UNION ALL
                SELECT 1 FROM catalog_company_products
                WHERE company_id = :companyId AND category_id = :categoryId AND active = true
            )
            """, nativeQuery = true)
    boolean hasLinkedProducts(@Param("companyId") Long companyId, @Param("categoryId") Long categoryId);

    List<Category> findAllByCompanyIdAndActiveTrueOrderByNameAsc(Long companyId);

    List<Category> findAllByCompanyIdOrderByNameAsc(Long companyId);

    Optional<Category> findByIdAndCompanyId(Long id, Long companyId);
}
