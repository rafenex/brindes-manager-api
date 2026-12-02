package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.XbzRequestReservation;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.XbzRequestReservationRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;

@Service
public class XbzQuotaService {

    private static final int LIMIT = 24;
    private static final Duration WINDOW = Duration.ofHours(24);

    public record Quota(long used, long remaining, int limit) {}
    public record Reservation<T>(T preparedRequest, Quota quota) {}

    private final CompanyRepository companies;
    private final XbzRequestReservationRepository reservations;
    private final Clock clock;

    public XbzQuotaService(CompanyRepository companies, XbzRequestReservationRepository reservations,
                           @Qualifier("xbzClock") Clock clock) {
        this.companies = companies;
        this.reservations = reservations;
        this.clock = clock;
    }

    public Quota read(long companyId) {
        return readAt(companyId, clock.instant().truncatedTo(ChronoUnit.MICROS));
    }

    // The caller receives authorization only after the independent transaction commits.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public <T> Reservation<T> reserve(long companyId, Supplier<T> prepare) {
        companies.findLockedById(companyId).orElseThrow();
        T request = prepare.get();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Quota quota = readAt(companyId, now);
        if (quota.remaining() == 0) {
            return new Reservation<>(null, quota);
        }
        reservations.deleteByCompanyIdAndReservedAtLessThanEqual(companyId, now.minus(WINDOW));
        reservations.save(new XbzRequestReservation(companyId, now));
        return new Reservation<>(request, totals(quota.used() + 1));
    }

    private Quota readAt(long companyId, Instant now) {
        return totals(reservations.countByCompanyIdAndReservedAtGreaterThanAndReservedAtLessThanEqual(
                companyId, now.minus(WINDOW), now));
    }

    private static Quota totals(long count) {
        return new Quota(count, Math.max(0, LIMIT - count), LIMIT);
    }
}
