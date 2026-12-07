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
    private boolean paidGenerationEnabled = false;
    private Cloudflare cloudflare = new Cloudflare();
    private Gemini gemini = new Gemini();

    @Getter
    @Setter
    public static class Cloudflare {
        private String accountId = "";
        private String apiToken = "";
        private String model = "@cf/black-forest-labs/flux-2-klein-4b";
        private String baseUrl = "https://api.cloudflare.com/client/v4";
        private int timeoutSeconds = 60;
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
