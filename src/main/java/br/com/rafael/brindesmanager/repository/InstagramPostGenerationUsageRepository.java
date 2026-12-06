package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.InstagramPostGenerationUsage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public interface InstagramPostGenerationUsageRepository extends JpaRepository<InstagramPostGenerationUsage, Long> {

    long countByCompanyIdAndUsageDateAndStatus(long companyId, LocalDate usageDate, String status);

    @Query("""
            select count(u) from InstagramPostGenerationUsage u
            where u.companyId = :companyId
              and u.usageDate = :usageDate
              and (
                  u.status = 'SUCCEEDED'
                  or (u.status = 'IN_PROGRESS' and u.createdAt >= :inProgressCutoff)
              )
            """)
    long countActiveOrSucceededForDay(
            @Param("companyId") long companyId,
            @Param("usageDate") LocalDate usageDate,
            @Param("inProgressCutoff") OffsetDateTime inProgressCutoff
    );
}
