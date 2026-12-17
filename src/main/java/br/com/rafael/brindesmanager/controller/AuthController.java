package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.AcceptInvitationRequest;
import br.com.rafael.brindesmanager.dto.request.LoginRequest;
import br.com.rafael.brindesmanager.dto.request.RegisterRequest;
import br.com.rafael.brindesmanager.dto.response.AcceptInvitationResponse;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationMetadataResponse;
import br.com.rafael.brindesmanager.service.AuthService;
import br.com.rafael.brindesmanager.service.PasswordResetService;
import br.com.rafael.brindesmanager.service.InvitationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final PasswordResetService recovery;

    @org.springframework.beans.factory.annotation.Value("${app.recovery.trust-real-ip:false}")
    private boolean trustRealIp;

    private String recoveryIp(HttpServletRequest request) {
        String realIp = trustRealIp ? request.getHeader("X-Real-IP") : null;
        return realIp == null || realIp.isBlank() ? request.getRemoteAddr() : realIp;
    }

    public record ForgotPassword(String email) {}
    public record ResetPassword(String token, String password, String confirmPassword) {}

    @PostMapping("/forgot-password")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void forgotPassword(@RequestBody ForgotPassword body, HttpServletRequest request) {
        recovery.request(body.email(), recoveryIp(request));
    }

    @PostMapping("/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@RequestBody ResetPassword body, HttpServletRequest request) {
        recovery.reset(body.token(), body.password(), body.confirmPassword(), recoveryIp(request));
    }
    private final InvitationService invitationService;

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@RequestBody(required = false) RegisterRequest request) {
        return authService.register(request);
    }

    @PostMapping("/login")
    public AuthResponse login(@RequestBody @Valid LoginRequest request, HttpServletRequest httpRequest) {
        return authService.login(request, extractClientIp(httpRequest));
    }

    @GetMapping("/invitations/{token}")
    public InvitationMetadataResponse getInvitation(@PathVariable String token) {
        return invitationService.getInvitationMetadata(token);
    }

    @PostMapping("/invitations/{token}/accept")
    @ResponseStatus(HttpStatus.CREATED)
    public AcceptInvitationResponse acceptInvitation(
            @PathVariable String token,
            @RequestBody @Valid AcceptInvitationRequest request) {
        return invitationService.acceptInvitation(token, request);
    }

    private String extractClientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int commaIndex = forwarded.indexOf(',');
            return (commaIndex >= 0 ? forwarded.substring(0, commaIndex) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }
}
