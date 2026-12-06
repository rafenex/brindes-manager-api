package br.com.rafael.brindesmanager.service;

public interface InstagramCaptionGeneratorClient {

    String generateCaption(CaptionGenerationRequest request);

    record CaptionGenerationRequest(
            String companyName,
            String productName,
            String productReference,
            String productDescription,
            String selectedVariantLabel,
            String scenarioName,
            String scenarioDescription,
            boolean defaultScenario,
            String postDetails
    ) {}
}
