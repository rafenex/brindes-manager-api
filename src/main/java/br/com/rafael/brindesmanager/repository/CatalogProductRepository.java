package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.CatalogProduct;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CatalogProductRepository extends JpaRepository<CatalogProduct, Long> {

    boolean existsByOwnerCompanyIdAndSourceAndReferenceIgnoreCase(Long ownerCompanyId, String source, String reference);

    Optional<CatalogProduct> findByOwnerCompanyIdAndSourceAndReferenceIgnoreCase(
            Long ownerCompanyId, String source, String reference);
}
