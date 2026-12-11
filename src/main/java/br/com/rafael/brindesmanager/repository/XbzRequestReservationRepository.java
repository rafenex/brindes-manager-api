package br.com.rafael.brindesmanager.repository;

import br.com.rafael.brindesmanager.entity.XbzRequestReservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;

public interface XbzRequestReservationRepository extends JpaRepository<XbzRequestReservation, Long> {
    long countByCompanyIdAndReservedAtGreaterThanAndReservedAtLessThanEqual(Long companyId, Instant start, Instant end);
    void deleteByCompanyIdAndReservedAtLessThanEqual(Long companyId, Instant end);
}
