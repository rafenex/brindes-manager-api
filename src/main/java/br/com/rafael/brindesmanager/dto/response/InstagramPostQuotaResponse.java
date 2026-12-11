package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record InstagramPostQuotaResponse(
        int dailyLimit,
        int usedToday,
        int remainingToday,
        LocalDate usageDate,
        OffsetDateTime resetsAt,
        boolean paidGenerationEnabled,
        boolean unlimited
) {
    public InstagramPostQuotaResponse(
            int dailyLimit,
            int usedToday,
            int remainingToday,
            LocalDate usageDate,
            OffsetDateTime resetsAt,
            boolean paidGenerationEnabled) {
        this(dailyLimit, usedToday, remainingToday, usageDate, resetsAt, paidGenerationEnabled, dailyLimit <= 0);
    }
}
