package br.com.rafael.brindesmanager.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;

@Component
@RequiredArgsConstructor
class LojaRequestGate {
    private final JdbcTemplate jdbc;

    static final class Limited extends ResponseStatusException {
        private final long seconds;

        Limited(long seconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "Limite de requisições da Loja Integrada atingido.");
            this.seconds = seconds;
        }

        long seconds() {
            return seconds;
        }
    }

    void acquire(String token) throws InterruptedException {
        String key = key(token);
        while (jdbc.update("""
                insert into loja_request_gate as gate (store_key,next_request)
                values (?,clock_timestamp() + interval '1.01 seconds')
                on conflict (store_key) do update set next_request = clock_timestamp() + interval '1.01 seconds'
                where gate.next_request <= clock_timestamp() and gate.blocked_until <= clock_timestamp()
                """, key) == 0) {
            Long wait = jdbc.queryForObject("""
                    select case when blocked_until > clock_timestamp()
                    then ceil(extract(epoch from blocked_until - clock_timestamp()))::bigint else 0 end
                    from loja_request_gate where store_key = ?
                    """, Long.class, key);
            if (wait != null && wait > 0) throw new Limited(wait);
            Thread.sleep(125);
        }
    }

    void block(String token, long seconds) {
        jdbc.update("""
                update loja_request_gate set blocked_until =
                    greatest(blocked_until, clock_timestamp() + (? * interval '1 second'))
                where store_key = ?
                """, seconds, key(token));
    }

    static long retrySeconds(String header, Instant now) {
        if (header == null) return 60;
        try {
            long seconds = Long.parseLong(header.strip());
            return seconds >= 0 ? Math.max(1, seconds) : 60;
        } catch (NumberFormatException ignored) {
            try {
                return Math.max(1, Duration.between(now,
                        ZonedDateTime.parse(header.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toSeconds() + 1);
            } catch (DateTimeParseException invalid) {
                return 60;
            }
        }
    }

    private static String key(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
