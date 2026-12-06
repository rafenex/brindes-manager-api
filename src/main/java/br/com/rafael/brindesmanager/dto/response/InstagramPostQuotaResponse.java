package br.com.rafael.brindesmanager.dto.response;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record InstagramPostQuotaResponse(
        int dailyLimit,
        int usedToday,
        int remainingToday,
        LocalDate usageDate,
        OffsetDateTime resetsAt,
        boolean paidGenerationEnabled
) {}
