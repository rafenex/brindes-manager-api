package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.LoginRequest;
import br.com.rafael.brindesmanager.dto.request.RegisterRequest;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.security.CustomUserDetails;
import br.com.rafael.brindesmanager.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final LoginProtectionService loginProtectionService;

    public AuthResponse register(RegisterRequest request) {
        throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Cadastro público desabilitado. O acesso ao sistema é exclusivo por convite."
        );
    }

    public AuthResponse login(LoginRequest request, String clientIp) {
        String normalizedEmail = request.email() == null ? "" : request.email().trim().toLowerCase(Locale.ROOT);
        loginProtectionService.verifyNotBlocked(normalizedEmail, clientIp);

        try {
            var authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            normalizedEmail,
                            request.password()
                    )
            );

            CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
            AppUser user = userDetails.getUser();
            loginProtectionService.recordSuccess(user.getId());
            String token = jwtService.generateToken(userDetails);

            return new AuthResponse(
                    token,
                    user.getId(),
                    user.getName(),
                    user.getEmail(),
                    user.getRole().name()
            );
        } catch (DisabledException ex) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Conta pendente de confirmação de e-mail ou desativada."
            );
        } catch (AuthenticationException ex) {
            loginProtectionService.recordFailure(normalizedEmail, clientIp);
            throw new BadCredentialsException("E-mail ou senha inválidos", ex);
        }
    }
}
