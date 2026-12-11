package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.XbzSettings;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface XbzSettingsRepository extends JpaRepository<XbzSettings, Long> {
    Optional<XbzSettings> findBySupplierIdAndCompanyId(Long supplierId, Long companyId);
}
