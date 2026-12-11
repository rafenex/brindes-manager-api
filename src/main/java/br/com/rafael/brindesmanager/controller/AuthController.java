package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.AcceptInvitationRequest;
import br.com.rafael.brindesmanager.dto.request.LoginRequest;
import br.com.rafael.brindesmanager.dto.request.RegisterRequest;
import br.com.rafael.brindesmanager.dto.response.AcceptInvitationResponse;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationMetadataResponse;
import br.com.rafael.brindesmanager.service.AuthService;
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
