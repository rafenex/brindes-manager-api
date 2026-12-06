package br.com.rafael.brindesmanager.dto.response;

public record InstagramPostScenarioResponse(
        Long id,
        String name,
        String description,
        boolean isDefault
) {}
