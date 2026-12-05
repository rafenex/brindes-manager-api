package br.com.rafael.brindesmanager.config;

import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class SuperAdminBootstrap {

    private static final Logger log = LoggerFactory.getLogger(SuperAdminBootstrap.class);
    private static final Pattern FOUR_DIGIT_NUMERIC = Pattern.compile("^\\d{4}$");

    private final AppUserRepository appUserRepository;
    private final CompanyRepository companyRepository;
    private final PasswordEncoder passwordEncoder;
    private final String superAdminEmail;
    private final String superAdminPassword;
    private final String superAdminName;
    private final String superAdminCompanyName;

    public SuperAdminBootstrap(
            AppUserRepository appUserRepository,
            CompanyRepository companyRepository,
            PasswordEncoder passwordEncoder,
            @Value("${app.super-admin.email:dvr.rafa@gmail.com}") String superAdminEmail,
            @Value("${app.super-admin.password:}") String superAdminPassword,
            @Value("${app.super-admin.name:Administrador do Sistema}") String superAdminName,
            @Value("${app.super-admin.company-name:Brindes Manager}") String superAdminCompanyName) {
        this.appUserRepository = appUserRepository;
        this.companyRepository = companyRepository;
        this.passwordEncoder = passwordEncoder;
        this.superAdminEmail = superAdminEmail;
        this.superAdminPassword = superAdminPassword;
        this.superAdminName = superAdminName;
        this.superAdminCompanyName = superAdminCompanyName;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void ensureSuperAdmin() {
        if (superAdminEmail == null || superAdminEmail.isBlank()) {
            return;
        }

        String normalizedEmail = superAdminEmail.trim().toLowerCase(Locale.ROOT);
        var existing = appUserRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existing.isPresent()) {
            AppUser user = existing.get();
            boolean changed = false;
            if (user.getRole() != UserRole.SUPER_ADMIN) {
                user.setRole(UserRole.SUPER_ADMIN);
                changed = true;
            }
            if (!Boolean.TRUE.equals(user.getEmailConfirmed())) {
                user.setEmailConfirmed(true);
                user.setEmailConfirmedAt(LocalDateTime.now());
                changed = true;
            }
            if (changed) {
                user.setUpdatedAt(LocalDateTime.now());
                appUserRepository.save(user);
                log.info("Configured initial SUPER_ADMIN role for existing account {}", normalizedEmail);
            }
            return;
        }

        if (superAdminPassword == null || superAdminPassword.isBlank()) {
            log.info("SUPER_ADMIN account {} not found and APP_SUPER_ADMIN_PASSWORD not set; skipping automatic creation.", normalizedEmail);
            return;
        }

        validateSuperAdminPassword(superAdminPassword);

        Company company = companyRepository.save(Company.builder()
                .name(superAdminCompanyName.isBlank() ? "Brindes Manager" : superAdminCompanyName.trim())
                .build());

        AppUser superAdmin = AppUser.builder()
                .name(superAdminName.isBlank() ? "Administrador do Sistema" : superAdminName.trim())
                .email(normalizedEmail)
                .password(passwordEncoder.encode(superAdminPassword))
                .role(UserRole.SUPER_ADMIN)
                .active(true)
                .emailConfirmed(true)
                .emailConfirmedAt(LocalDateTime.now())
                .failedLoginAttempts(0)
                .lockoutLevel(0)
                .company(company)
                .build();

        appUserRepository.save(superAdmin);
        log.info("Provisioned initial SUPER_ADMIN account {} from environment configuration.", normalizedEmail);
    }

    public static void validateSuperAdminPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < 6 || FOUR_DIGIT_NUMERIC.matcher(rawPassword).matches()) {
            throw new IllegalStateException(
                    "A senha do SUPER_ADMIN deve ter pelo menos 6 caracteres e não pode ser uma senha de apenas 4 dígitos numéricos."
            );
        }
    }
}
