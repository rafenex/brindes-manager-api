package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.*;

@Service
public class PasswordResetService {
    private final AppUserRepository users;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final EmailSender sender;
    private final String linkPrefix;
    private final SecureRandom random = new SecureRandom();
    private final ThreadPoolExecutor deliveries = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(100), new ThreadPoolExecutor.DiscardPolicy());

    private record Window(long start, int count) {}
    private final Map<String, Window> attempts = new HashMap<>();
    private static final long WINDOW = Duration.ofMinutes(15).toNanos();

    public PasswordResetService(AppUserRepository users, JdbcTemplate jdbc, PasswordEncoder encoder,
                                EmailSender sender, @Value("${app.frontend.base-url}") String base) {
        this.users = users;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.sender = sender;
        URI uri = URI.create(base.trim());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()))))) {
            throw new IllegalArgumentException("APP_FRONTEND_BASE_URL inválida");
        }
        linkPrefix = uri.toString().replaceAll("/+$", "") + "/redefinir-senha#";
    }

    @PreDestroy
    void stop() {
        deliveries.shutdown();
    }

    private synchronized boolean allow(String key, int limit) {
        long now = System.nanoTime();
        Window window = attempts.get(key);
        if (window == null || now - window.start() >= WINDOW) {
            if (attempts.size() >= 10000) {
                attempts.values().removeIf(w -> now - w.start() >= WINDOW);
                if (attempts.size() >= 10000) return false;
            }
            window = new Window(now, 0);
        }
        if (window.count() >= limit) return false;
        attempts.put(key, new Window(window.start(), window.count() + 1));
        return true;
    }

    public void request(String input, String ip) {
        if (!allow("request:" + ip, 30) || input == null || input.length() > 160) return;
        String email = input.strip().toLowerCase(Locale.ROOT);
        if (email.isBlank() || !allow("email:" + email, 3)) return;
        deliveries.execute(() -> deliver(email));
    }

    private void deliver(String email) {
        try {
            users.findByEmailIgnoreCaseAndActiveTrue(email)
                    .filter(u -> u.getDeletedAt() == null && Boolean.TRUE.equals(u.getEmailConfirmed()))
                    .ifPresent(user -> {
                        byte[] bytes = new byte[32];
                        random.nextBytes(bytes);
                        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                        String hash = InvitationService.hashToken(token);
                        jdbc.update("""
                                INSERT INTO password_resets(user_id, email, token_hash, expires_at)
                                VALUES (?, ?, ?, now() + interval '30 minutes')
                                ON CONFLICT (user_id) DO UPDATE SET email = excluded.email,
                                    token_hash = excluded.token_hash, expires_at = excluded.expires_at
                                """, user.getId(), user.getEmail(), hash);
                        try {
                            sender.sendPasswordResetEmail(user.getEmail(), linkPrefix + token);
                        } catch (RuntimeException failure) {
                            jdbc.update("DELETE FROM password_resets WHERE token_hash = ?", hash);
                            throw failure;
                        }
                    });
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(getClass()).warn("Falha ao processar recuperação de senha.");
        }
    }

    private record Account(long id, UserRole role) {}

    @Transactional
    public void reset(String token, String password, String confirmation, String ip) {
        if (!allow("reset:" + ip, 30)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw invalidLink();
        String hash = InvitationService.hashToken(token);
        Account account = jdbc.query("""
                SELECT u.id, u.role FROM app_users u JOIN password_resets r ON r.user_id = u.id
                WHERE r.token_hash = ? AND r.expires_at > clock_timestamp() AND r.email = u.email
                  AND u.active AND u.email_confirmed AND u.deleted_at IS NULL
                FOR UPDATE OF u, r
                """, (rs, row) -> new Account(rs.getLong(1), UserRole.valueOf(rs.getString(2))), hash)
                .stream().findFirst().orElseThrow(this::invalidLink);
        if (password == null || password.isBlank() || !password.equals(confirmation)
                || password.getBytes(StandardCharsets.UTF_8).length > 72
                || (account.role() == UserRole.SUPER_ADMIN ? password.length() < 6 : !password.matches("[0-9]{4}"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confira a senha e a confirmação para seu perfil.");
        }
        jdbc.update("UPDATE app_users SET password = ?, updated_at = now() WHERE id = ?",
                encoder.encode(password), account.id());
        jdbc.update("DELETE FROM password_resets WHERE token_hash = ?", hash);
    }

    private ResponseStatusException invalidLink() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Link inválido ou expirado.");
    }
}
