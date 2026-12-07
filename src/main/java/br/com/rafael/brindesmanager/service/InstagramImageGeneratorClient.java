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

    record TokenUsage(
            Integer inputTokens,
            Integer outputTokens,
            Integer totalTokens,
            Integer inputTextTokens,
            Integer inputImageTokens
    ) {}

    record GeneratedImage(
            byte[] bytes,
            String contentType,
            int width,
            int height,
            String provider,
            String model,
            TokenUsage tokenUsage
    ) {
        public GeneratedImage(byte[] bytes, String contentType, int width, int height) {
            this(bytes, contentType, width, height, "OPENAI", "gpt-image-2", null);
        }
    }
}
