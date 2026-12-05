package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.LoginIpAttempt;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.LoginIpAttemptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class LoginProtectionService {

    public static final int ACCOUNT_MAX_FAILED_ATTEMPTS = 5;
    public static final int IP_MAX_FAILED_ATTEMPTS = 20;
    public static final Duration IP_WINDOW_DURATION = Duration.ofMinutes(15);
    public static final Duration IP_LOCKOUT_DURATION = Duration.ofMinutes(15);

    private static final String LOCKOUT_MESSAGE =
            "Muitas tentativas inválidas. Aguarde alguns minutos antes de tentar novamente.";

    private final AppUserRepository appUserRepository;
    private final LoginIpAttemptRepository loginIpAttemptRepository;

    @Transactional(readOnly = true)
    public void verifyNotBlocked(String rawEmail, String clientIp) {
        LocalDateTime now = LocalDateTime.now();
        String normalizedIp = normalizeIp(clientIp);
        if (normalizedIp != null) {
            loginIpAttemptRepository.findByIpAddress(normalizedIp)
                    .filter(attempt -> attempt.getLockedUntil() != null && attempt.getLockedUntil().isAfter(now))
                    .ifPresent(attempt -> {
                        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, LOCKOUT_MESSAGE);
                    });
        }

        String normalizedEmail = normalizeEmail(rawEmail);
        if (normalizedEmail != null) {
            appUserRepository.findByEmailIgnoreCase(normalizedEmail)
                    .filter(user -> user.getLockedUntil() != null && user.getLockedUntil().isAfter(now))
                    .ifPresent(user -> {
                        throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, LOCKOUT_MESSAGE);
                    });
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(String rawEmail, String clientIp) {
        LocalDateTime now = LocalDateTime.now();
        recordIpFailure(normalizeIp(clientIp), now);
        recordAccountFailure(normalizeEmail(rawEmail), now);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSuccess(Long userId) {
        if (userId == null) {
            return;
        }
        appUserRepository.findById(userId).ifPresent(user -> {
            boolean hasState = (user.getFailedLoginAttempts() != null && user.getFailedLoginAttempts() > 0)
                    || (user.getLockoutLevel() != null && user.getLockoutLevel() > 0)
                    || user.getLockedUntil() != null;
            if (hasState) {
                user.setFailedLoginAttempts(0);
                user.setLockoutLevel(0);
                user.setLockedUntil(null);
                user.setUpdatedAt(LocalDateTime.now());
                appUserRepository.save(user);
            }
        });
    }

    private void recordAccountFailure(String normalizedEmail, LocalDateTime now) {
        if (normalizedEmail == null) {
            return;
        }
        appUserRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(user -> {
            int failures = (user.getFailedLoginAttempts() == null ? 0 : user.getFailedLoginAttempts()) + 1;
            if (failures >= ACCOUNT_MAX_FAILED_ATTEMPTS) {
                int currentLevel = user.getLockoutLevel() == null ? 0 : user.getLockoutLevel();
                Duration lockoutDuration = lockoutDurationForLevel(currentLevel);
                user.setFailedLoginAttempts(0);
                user.setLockoutLevel(currentLevel + 1);
                user.setLockedUntil(now.plus(lockoutDuration));
            } else {
                user.setFailedLoginAttempts(failures);
            }
            user.setUpdatedAt(now);
            appUserRepository.save(user);
        });
    }

    private void recordIpFailure(String normalizedIp, LocalDateTime now) {
        if (normalizedIp == null) {
            return;
        }
        LoginIpAttempt attempt = loginIpAttemptRepository.findByIpAddress(normalizedIp)
                .orElseGet(() -> LoginIpAttempt.builder()
                        .ipAddress(normalizedIp)
                        .failedAttempts(0)
                        .windowStartedAt(now)
                        .updatedAt(now)
                        .build());

        if (attempt.getWindowStartedAt() == null
                || attempt.getWindowStartedAt().plus(IP_WINDOW_DURATION).isBefore(now)) {
            attempt.setWindowStartedAt(now);
            attempt.setFailedAttempts(0);
            attempt.setLockedUntil(null);
        }

        int failures = (attempt.getFailedAttempts() == null ? 0 : attempt.getFailedAttempts()) + 1;
        attempt.setFailedAttempts(failures);
        if (failures >= IP_MAX_FAILED_ATTEMPTS) {
            attempt.setLockedUntil(now.plus(IP_LOCKOUT_DURATION));
        }
        attempt.setUpdatedAt(now);
        loginIpAttemptRepository.save(attempt);
    }

    public static Duration lockoutDurationForLevel(int level) {
        if (level <= 0) {
            return Duration.ofMinutes(15);
        }
        if (level == 1) {
            return Duration.ofMinutes(30);
        }
        return Duration.ofMinutes(60);
    }

    private String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeIp(String ip) {
        if (ip == null || ip.isBlank()) {
            return null;
        }
        String trimmed = ip.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }
}
