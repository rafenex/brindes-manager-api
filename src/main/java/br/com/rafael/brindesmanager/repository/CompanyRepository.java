package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.Company;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CompanyRepository extends JpaRepository<Company, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select company from Company company where company.id = :id")
    Optional<Company> findLockedById(@Param("id") Long id);

    Optional<Company> findByIdAndActiveTrue(Long id);

    List<Company> findAllByActiveTrueOrderByNameAsc();

    boolean existsByCodeIgnoreCase(String code);

    boolean existsByCodeIgnoreCaseAndIdNot(String code, Long id);

    Optional<Company> findByPublicDomainIgnoreCaseAndActiveTrue(String publicDomain);

    boolean existsByPublicDomainIgnoreCase(String publicDomain);

    boolean existsByPublicDomainIgnoreCaseAndIdNot(String publicDomain, Long id);
}
