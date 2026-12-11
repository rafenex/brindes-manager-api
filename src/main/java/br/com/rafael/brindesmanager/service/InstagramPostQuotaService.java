package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.config.InstagramPostProperties;
import br.com.rafael.brindesmanager.dto.response.InstagramPostQuotaResponse;
import br.com.rafael.brindesmanager.entity.InstagramPostGenerationUsage;
import br.com.rafael.brindesmanager.repository.InstagramPostGenerationUsageRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

@Service
public class InstagramPostQuotaService {

    public static final ZoneId BRASILIA_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final long ADVISORY_LOCK_NAMESPACE = 380_000L;
    private static final long IN_PROGRESS_STALE_MINUTES = 2L;

    private final InstagramPostGenerationUsageRepository usageRepository;
    private final JdbcTemplate jdbc;
    private final InstagramPostProperties properties;
    private final Clock clock;

    @Autowired
    public InstagramPostQuotaService(
            InstagramPostGenerationUsageRepository usageRepository,
            JdbcTemplate jdbc,
            InstagramPostProperties properties) {
        this(usageRepository, jdbc, properties, Clock.system(BRASILIA_ZONE));
    }

    InstagramPostQuotaService(
            InstagramPostGenerationUsageRepository usageRepository,
            JdbcTemplate jdbc,
            InstagramPostProperties properties,
            Clock clock) {
        this.usageRepository = usageRepository;
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    public LocalDate currentBrasiliaDate() {
        return LocalDate.now(clock.withZone(BRASILIA_ZONE));
    }

    public OffsetDateTime nextBrasiliaMidnight(LocalDate usageDate) {
        return usageDate.plusDays(1).atStartOfDay(BRASILIA_ZONE).toOffsetDateTime();
    }

    @Transactional(readOnly = true)
    public InstagramPostQuotaResponse getQuota(long companyId) {
        LocalDate today = currentBrasiliaDate();
        int dailyLimit = resolveDailyLimit();
        int used = (int) usageRepository.countByCompanyIdAndUsageDateAndStatus(
                companyId, today, InstagramPostGenerationUsage.STATUS_SUCCEEDED);
        boolean unlimited = dailyLimit <= 0;
        int remaining = unlimited ? Integer.MAX_VALUE : Math.max(0, dailyLimit - used);
        return new InstagramPostQuotaResponse(
                dailyLimit,
                used,
                remaining,
                today,
                nextBrasiliaMidnight(today),
                properties.isPaidGenerationEnabled(),
                unlimited
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long reserveGenerationSlot(long companyId, long productId, long userId) {
        // Serializa reservas concorrentes por empresa sem manter o lock durante a chamada externa de IA
        jdbc.query("select pg_advisory_xact_lock(?)", rs -> {}, ADVISORY_LOCK_NAMESPACE + companyId);

        LocalDate today = currentBrasiliaDate();
        int dailyLimit = resolveDailyLimit();
        OffsetDateTime now = OffsetDateTime.now(clock.withZone(BRASILIA_ZONE));

        if (dailyLimit > 0) {
            OffsetDateTime staleCutoff = now.minusMinutes(IN_PROGRESS_STALE_MINUTES);
            long activeOrSucceeded = usageRepository.countActiveOrSucceededForDay(companyId, today, staleCutoff);
            if (activeOrSucceeded >= dailyLimit) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        String.format(
                                "Limite diário de %d imagens da empresa atingido. O saldo renova à meia-noite (horário de Brasília).",
                                dailyLimit
                        )
                );
            }
        }

        InstagramPostGenerationUsage saved = usageRepository.save(InstagramPostGenerationUsage.builder()
                .companyId(companyId)
                .productId(productId)
                .userId(userId)
                .usageDate(today)
                .status(InstagramPostGenerationUsage.STATUS_IN_PROGRESS)
                .createdAt(now)
                .build());
        return saved.getId();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSucceeded(long usageId) {
        markSucceeded(usageId, null, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSucceeded(
            long usageId,
            String provider,
            String model,
            InstagramImageGeneratorClient.TokenUsage tokenUsage) {
        usageRepository.findById(usageId).ifPresent(usage -> {
            usage.setStatus(InstagramPostGenerationUsage.STATUS_SUCCEEDED);
            usage.setProviderErrorCode(null);
            usage.setProvider(truncate(provider, 40));
            usage.setModel(truncate(model, 80));
            if (tokenUsage != null) {
                usage.setInputTokens(tokenUsage.inputTokens());
                usage.setOutputTokens(tokenUsage.outputTokens());
                usage.setTotalTokens(tokenUsage.totalTokens());
                usage.setInputTextTokens(tokenUsage.inputTextTokens());
                usage.setInputImageTokens(tokenUsage.inputImageTokens());
            }
            usage.setCompletedAt(OffsetDateTime.now(clock.withZone(BRASILIA_ZONE)));
            usageRepository.save(usage);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(long usageId, String providerErrorCode) {
        usageRepository.findById(usageId).ifPresent(usage -> {
            usage.setStatus(InstagramPostGenerationUsage.STATUS_FAILED);
            usage.setProviderErrorCode(truncate(providerErrorCode, 80));
            usage.setCompletedAt(OffsetDateTime.now(clock.withZone(BRASILIA_ZONE)));
            usageRepository.save(usage);
        });
    }

    private int resolveDailyLimit() {
        return Math.max(0, properties.getDailyLimit());
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }
}
