package br.com.rafael.brindesmanager.service;

public interface InstagramImageGeneratorClient {

    GeneratedImage generate(ImageGenerationRequest request);

    record ImageGenerationRequest(
            String productName,
            String productReference,
            String productDescription,
            String selectedVariantLabel,
            String referenceImageUrl,
            String scenarioName,
            String scenarioDescription,
            boolean defaultScenario,
            String postDetails
    ) {}

    record GeneratedImage(
            byte[] bytes,
            String contentType,
            int width,
            int height
    ) {}
}
