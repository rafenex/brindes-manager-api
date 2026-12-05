package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.dto.response.UserResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.CustomUserDetails;
import br.com.rafael.brindesmanager.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;

public final class TestAuthSupport {

    private TestAuthSupport() {
    }

    public static AuthResponse seedCompanyAndUser(
            CompanyRepository companyRepository,
            AppUserRepository appUserRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            String name,
            String companyName,
            String email,
            String rawPassword,
            UserRole role) {
        Company company = companyRepository.save(Company.builder().name(companyName).build());
        return seedUserInCompany(appUserRepository, passwordEncoder, jwtService, company, name, email, rawPassword, role);
    }

    public static AuthResponse seedUserInCompany(
            AppUserRepository appUserRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            Company company,
            String name,
            String email,
            String rawPassword,
            UserRole role) {
        AppUser saved = appUserRepository.save(AppUser.builder()
                .name(name)
                .email(email)
                .password(passwordEncoder.encode(rawPassword))
                .role(role)
                .active(true)
                .emailConfirmed(true)
                .emailConfirmedAt(LocalDateTime.now())
                .failedLoginAttempts(0)
                .lockoutLevel(0)
                .company(company)
                .build());
        String token = jwtService.generateToken(new CustomUserDetails(saved));
        return new AuthResponse(token, saved.getId(), saved.getName(), saved.getEmail(), saved.getRole().name());
    }

    public static UserResponse toUserResponse(AuthResponse auth) {
        return new UserResponse(auth.userId(), auth.name(), auth.email(), auth.role(), true);
    }
}
