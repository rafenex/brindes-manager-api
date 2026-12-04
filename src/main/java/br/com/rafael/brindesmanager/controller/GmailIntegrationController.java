package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.GmailIntegrationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.Duration;

@RestController
@RequestMapping("/api/integrations/gmail")
@RequiredArgsConstructor
public class GmailIntegrationController {
    private static final String COOKIE = "gmail_oauth_browser";
    private static final String CALLBACK = "/api/integrations/gmail/oauth/callback";
    private final GmailIntegrationService gmail;
    private final CurrentUserService user;
    private final Environment environment;

    public record Configuration(@Size(max=512) String clientId, @Size(max=2048) String clientSecret,
                                @NotBlank @Size(max=254) @Pattern(regexp="[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+")
                                String sender, boolean automatic) {
        @Override public String toString() { return "Gmail OAuth configuration"; }
    }
    public record Authorization(String url) {
        @Override public String toString() { return "Gmail OAuth consent"; }
    }

    @GetMapping
    GmailIntegrationService.Status status() {
        return gmail.status(user.getCurrentCompanyId());
    }

    @PutMapping
    GmailIntegrationService.Status configure(@Valid @RequestBody Configuration data) {
        return gmail.configure(user.getCurrentCompanyId(), data.clientId(), data.clientSecret(), data.sender(), data.automatic());
    }

    @PostMapping("/oauth/start")
    ResponseEntity<Authorization> authorize(HttpServletRequest request) {
        var account = user.getCurrentUser();
        var authorization = gmail.authorize(account.getCompany().getId(), account.getId());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(authorization.browser(), request, 600))
                .body(new Authorization(authorization.url()));
    }

    @GetMapping("/oauth/callback")
    ResponseEntity<Void> callback(@RequestParam(required=false) String state, @RequestParam(required=false) String code,
                                 @CookieValue(name=COOKIE, required=false) String browser, HttpServletRequest request) {
        boolean connected = gmail.callback(state, browser, code);
        String target = environment.getProperty("app.gmail.ui-url", "http://localhost:4200/integrations");
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .header(HttpHeaders.SET_COOKIE, cookie("", request, 0))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer")
                .location(URI.create(target + (target.contains("?") ? "&" : "?") + "gmail=" + (connected ? "connected" : "error")))
                .build();
    }

    private String cookie(String value, HttpServletRequest request, int seconds) {
        return ResponseCookie.from(COOKIE, value).path(CALLBACK).httpOnly(true).sameSite("Lax")
                .secure(request.isSecure()).maxAge(Duration.ofSeconds(seconds)).build().toString();
    }

    @DeleteMapping("/connection")
    GmailIntegrationService.Status disconnect() {
        return gmail.disconnect(user.getCurrentCompanyId());
    }

    @PostMapping("/sync")
    GmailIntegrationService.Status sync() {
        return gmail.sync(user.getCurrentCompanyId());
    }
}
