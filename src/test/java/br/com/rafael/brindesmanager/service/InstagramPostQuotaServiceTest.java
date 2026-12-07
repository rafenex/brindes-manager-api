package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import br.com.rafael.brindesmanager.entity.InstagramPostGenerationUsage;
import br.com.rafael.brindesmanager.repository.InstagramPostGenerationUsageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InstagramPostQuotaServiceTest {

    @Mock
    private InstagramPostGenerationUsageRepository usageRepository;

    @Mock
    private JdbcTemplate jdbc;

    private InstagramPostProperties properties;

    @BeforeEach
    void setUp() {
        properties = new InstagramPostProperties();
        properties.setDailyLimit(3);
        properties.setPaidGenerationEnabled(false);
    }

    @Test
    void computesBrasiliaDateAndResetsAtBrasiliaMidnight() {
        // 2026-12-06 23:59:30 BRT (-03:00) == 2026-12-07T02:59:30Z
        Clock beforeMidnight = Clock.fixed(Instant.parse("2026-12-07T02:59:30Z"), ZoneId.of("UTC"));
        var serviceBefore = new InstagramPostQuotaService(usageRepository, jdbc, properties, beforeMidnight);

        when(usageRepository.countByCompanyIdAndUsageDateAndStatus(10L, LocalDate.of(2026, 12, 6), "SUCCEEDED"))
                .thenReturn(3L);

        var quotaBefore = serviceBefore.getQuota(10L);
        assertThat(quotaBefore.usageDate()).isEqualTo(LocalDate.of(2026, 12, 6));
        assertThat(quotaBefore.usedToday()).isEqualTo(3);
        assertThat(quotaBefore.remainingToday()).isZero();
        assertThat(quotaBefore.paidGenerationEnabled()).isFalse();

        // 1 minuto depois: 2026-12-07 00:00:30 BRT (-03:00) == 2026-12-07T03:00:30Z
        Clock afterMidnight = Clock.fixed(Instant.parse("2026-12-07T03:00:30Z"), ZoneId.of("UTC"));
        var serviceAfter = new InstagramPostQuotaService(usageRepository, jdbc, properties, afterMidnight);

        when(usageRepository.countByCompanyIdAndUsageDateAndStatus(10L, LocalDate.of(2026, 12, 7), "SUCCEEDED"))
                .thenReturn(0L);

        var quotaAfter = serviceAfter.getQuota(10L);
        assertThat(quotaAfter.usageDate()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(quotaAfter.usedToday()).isZero();
        assertThat(quotaAfter.remainingToday()).isEqualTo(3);
    }

    @Test
    void reservesSlotWhenUnderLimitAndRejectsWhenDailyLimitReached() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneId.of("UTC"));
        var service = new InstagramPostQuotaService(usageRepository, jdbc, properties, clock);

        doNothing().when(jdbc).query(anyString(), any(RowCallbackHandler.class), anyLong());
        when(usageRepository.countActiveOrSucceededForDay(eq(10L), eq(LocalDate.of(2026, 12, 6)), any()))
                .thenReturn(2L);
        when(usageRepository.save(any())).thenAnswer(inv -> {
            InstagramPostGenerationUsage u = inv.getArgument(0);
            u.setId(99L);
            return u;
        });

        Long usageId = service.reserveGenerationSlot(10L, 50L, 7L);
        assertThat(usageId).isEqualTo(99L);

        // Quando já atingiu 3 no dia -> 429 Too Many Requests
        when(usageRepository.countActiveOrSucceededForDay(eq(10L), eq(LocalDate.of(2026, 12, 6)), any()))
                .thenReturn(3L);

        assertThatThrownBy(() -> service.reserveGenerationSlot(10L, 50L, 7L))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(rse.getReason()).contains("Limite diário de 3 imagens");
                });
    }

    @Test
    void marksSucceededAndFailedCorrectly() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneId.of("UTC"));
        var service = new InstagramPostQuotaService(usageRepository, jdbc, properties, clock);

        InstagramPostGenerationUsage usage = InstagramPostGenerationUsage.builder()
                .id(77L)
                .companyId(10L)
                .status(InstagramPostGenerationUsage.STATUS_IN_PROGRESS)
                .build();
        when(usageRepository.findById(77L)).thenReturn(Optional.of(usage));

        service.markFailed(77L, "PROVIDER_FREE_QUOTA_EXCEEDED");

        ArgumentCaptor<InstagramPostGenerationUsage> captor = ArgumentCaptor.forClass(InstagramPostGenerationUsage.class);
        verify(usageRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(InstagramPostGenerationUsage.STATUS_FAILED);
        assertThat(captor.getValue().getProviderErrorCode()).isEqualTo("PROVIDER_FREE_QUOTA_EXCEEDED");
        assertThat(captor.getValue().getCompletedAt()).isNotNull();
    }

    @Test
    void allowsUnlimitedGenerationsWhenDailyLimitIsDisabled() {
        properties.setDailyLimit(0);
        Clock clock = Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneId.of("UTC"));
        var service = new InstagramPostQuotaService(usageRepository, jdbc, properties, clock);

        doNothing().when(jdbc).query(anyString(), any(RowCallbackHandler.class), anyLong());
        when(usageRepository.countByCompanyIdAndUsageDateAndStatus(10L, LocalDate.of(2026, 12, 6), "SUCCEEDED"))
                .thenReturn(5L);
        when(usageRepository.save(any())).thenAnswer(inv -> {
            InstagramPostGenerationUsage u = inv.getArgument(0);
            u.setId(101L);
            return u;
        });

        var quota = service.getQuota(10L);
        assertThat(quota.unlimited()).isTrue();
        assertThat(quota.dailyLimit()).isZero();
        assertThat(quota.usedToday()).isEqualTo(5);

        Long usageId = service.reserveGenerationSlot(10L, 50L, 7L);
        assertThat(usageId).isEqualTo(101L);
    }
}
