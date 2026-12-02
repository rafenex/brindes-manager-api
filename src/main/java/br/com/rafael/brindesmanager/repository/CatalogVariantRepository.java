package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.CatalogVariant;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CatalogVariantRepository extends JpaRepository<CatalogVariant, Long> {
}
