package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.enums.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CustomerOrderRepository extends JpaRepository<CustomerOrder, Long> {

    List<CustomerOrder> findAllByCompanyIdAndActiveTrueOrderByCreatedAtDesc(Long companyId);

    Optional<CustomerOrder> findByIdAndCompanyIdAndActiveTrue(
            Long id,
            Long companyId
    );

    @Query("""
            select o from CustomerOrder o
            join fetch o.customer c
            where o.company.id = :companyId
              and o.active = true
              and o.status in :statuses
              and o.followUpDate is not null
              and o.followUpCompletedAt is null
              and o.followUpDate <= :maxDate
            order by o.followUpDate asc, o.id asc
            """)
    List<CustomerOrder> findPendingFollowUps(
            @Param("companyId") Long companyId,
            @Param("statuses") Collection<OrderStatus> statuses,
            @Param("maxDate") LocalDate maxDate
    );
}