package br.com.rafael.brindesmanager.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.instagram-post")
@Getter
@Setter
public class InstagramPostProperties {

    private int dailyLimit = 0;
    private boolean paidGenerationEnabled = true;
    private OpenAi openai = new OpenAi();
    private Gemini gemini = new Gemini();

    @Getter
    @Setter
    public static class OpenAi {
        private String apiKey = "";
        private String model = "gpt-image-2";
        private String size = "1024x1280";
        private String quality = "medium";
        private String baseUrl = "https://api.openai.com/v1";
        private int timeoutSeconds = 120;
    }

    @Getter
    @Setter
    public static class Gemini {
        private String apiKey = "";
        private String model = "gemini-3.5-flash-lite";
        private String baseUrl = "https://generativelanguage.googleapis.com/v1beta";
        private int timeoutSeconds = 30;
    }
}
