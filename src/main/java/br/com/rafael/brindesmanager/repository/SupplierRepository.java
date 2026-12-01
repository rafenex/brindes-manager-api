package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.Supplier;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;
import java.util.Optional;

public interface SupplierRepository extends JpaRepository<Supplier, Long> {

    List<Supplier> findAllByCompanyIdOrderByNameAsc(Long companyId);

    Optional<Supplier> findByIdAndCompanyId(Long id, Long companyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Supplier> findOneByIdAndCompanyId(Long id, Long companyId);
}
