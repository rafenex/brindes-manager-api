package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.InstagramPostScenario;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InstagramPostScenarioRepository extends JpaRepository<InstagramPostScenario, Long> {

    @Query("""
            select s from InstagramPostScenario s
            where s.defaultScenario = true or s.companyId = :companyId
            order by s.defaultScenario desc, lower(s.name) asc, s.id asc
            """)
    List<InstagramPostScenario> findAllAvailableForCompany(@Param("companyId") long companyId);

    @Query("""
            select s from InstagramPostScenario s
            where s.id = :id and (s.defaultScenario = true or s.companyId = :companyId)
            """)
    Optional<InstagramPostScenario> findAvailableByIdForCompany(@Param("id") long id, @Param("companyId") long companyId);

    Optional<InstagramPostScenario> findByIdAndCompanyId(long id, long companyId);
}
