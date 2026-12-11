package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class GmailIntegrationService {
    static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final GmailClient gmail;
    private final XbzCredentialCipher cipher;
    private final StoreQuoteService quotes;
    private final TransactionTemplate transactions;
    private final Environment environment;
    private final NotificationService notifications;

    public record Status(boolean configured, boolean connected, String mailbox, String sender, boolean automatic,
                         boolean schedulerEnabled, OffsetDateTime lastSyncAt, int imported, String error,
                         boolean authorizationFailed) {}
    public record Authorization(String url, String browser) {}
    private record Settings(String id, String secret, String sender, boolean automatic, String refresh,
                            String access, OffsetDateTime expires, String mailbox, OffsetDateTime lastSync,
                            OffsetDateTime lastSuccess, int imported, String error, boolean authorizationFailed) {}

    private boolean schedulerEnabled() {
        return environment.getProperty("app.gmail.auto-sync-enabled", Boolean.class, false);
    }

    private String callbackUri() {
        return environment.getRequiredProperty("app.gmail.callback-uri");
    }

    public Status status(long company) {
        var s = settings(company, false);
        return s == null ? new Status(false, false, null, null, false, schedulerEnabled(), null, 0, null, false)
                : new Status(true, s.refresh() != null && !s.authorizationFailed(), s.mailbox(), s.sender(),
                s.automatic(), schedulerEnabled(), s.lastSync(), s.imported(), s.error(), s.authorizationFailed());
    }

    @Transactional
    public Status configure(long company, String id, String secret, String sender, boolean automatic) {
        var previous = settings(company, true);
        if (previous == null || nonblank(id) || nonblank(secret)) {
            if (!nonblank(id) || !nonblank(secret)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe o ID e o segredo do cliente OAuth.");
            }
            jdbc.update("""
                    insert into gmail_settings (company_id,client_id,client_secret,sender,automatic) values (?,?,?,?,?)
                    on conflict (company_id) do update set client_id=excluded.client_id, client_secret=excluded.client_secret,
                        sender=excluded.sender, automatic=excluded.automatic, refresh_token=null, access_token=null,
                        expires_at=null, mailbox=null, last_success_at=null, error=null, authorization_failed=false
                    """, company, encrypt(company, "id", id.strip()), encrypt(company, "secret", secret.strip()), sender, automatic);
            jdbc.update("delete from gmail_oauth_states where company_id=?", company);
        } else {
            jdbc.update("""
                    update gmail_settings set last_success_at=case when sender<>? then null else last_success_at end,
                        sender=?, automatic=? where company_id=?
                    """, sender, sender, automatic, company);
        }
        return status(company);
    }

    @Transactional
    public Authorization authorize(long company, long user) {
        var s = settings(company, true);
        if (s == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Salve a configuração OAuth primeiro.");
        String state = random();
        String browser = random();
        jdbc.update("delete from gmail_oauth_states where expires_at<now() or company_id=? and user_id=?", company, user);
        jdbc.update("""
                insert into gmail_oauth_states(state_hash,browser_hash,company_id,user_id,expires_at)
                values (?,?,?,?,now()+interval '10 minutes')
                """, hash(state), hash(browser), company, user);
        var url = UriComponentsBuilder.fromUriString("https://accounts.google.com/o/oauth2/v2/auth")
                .queryParam("client_id", decrypt(company, "id", s.id())).queryParam("redirect_uri", callbackUri())
                .queryParam("response_type", "code").queryParam("scope", SCOPE).queryParam("access_type", "offline")
                .queryParam("prompt", "consent").queryParam("state", state)
                .queryParam("code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(digest(browser)))
                .queryParam("code_challenge_method", "S256").build().encode().toUriString();
        return new Authorization(url, browser);
    }

    @Transactional
    public boolean callback(String state, String browser, String code) {
        if (!validNonce(state) || !validNonce(browser)) return false;
        String stateHash = hash(state);
        String browserHash = hash(browser);
        var candidates = jdbc.queryForList("select company_id from gmail_oauth_states where state_hash=? and browser_hash=?",
                Long.class, stateHash, browserHash);
        if (candidates.isEmpty()) return false;
        long company = candidates.getFirst();
        var s = settings(company, true);
        if (s == null) return false;
        int consumed = jdbc.update("""
                delete from gmail_oauth_states s using app_users u
                where s.state_hash=? and s.browser_hash=? and s.expires_at>now() and u.id=s.user_id
                  and u.company_id=s.company_id and u.active and u.deleted_at is null and u.role='ADMIN'
                """, stateHash, browserHash);
        if (consumed == 0) return false;
        if (!nonblank(code)) {
            jdbc.update("update gmail_settings set error=? where company_id=?", "O consentimento do Gmail não foi concluído.", company);
            return false;
        }
        try {
            var tokens = tokens(company, s, "authorization_code", code, callbackUri(), browser);
            String refresh = tokens.path("refresh_token").asText("");
            if (refresh.isBlank()) throw new GmailClient.Failure(true);
            String access = access(tokens);
            String mailbox = gmail.read(access, "profile", null, null).path("emailAddress").asText("").strip().toLowerCase(Locale.ROOT);
            if (mailbox.isBlank() || mailbox.length() > 254) throw new GmailClient.Failure(false);
            jdbc.update("""
                    update gmail_settings set refresh_token=?,access_token=?,expires_at=?,mailbox=?,
                        last_success_at=case when mailbox=? then last_success_at else null end,
                        authorization_failed=false,error=null where company_id=?
                    """, encrypt(company, "refresh", refresh), encrypt(company, "access", access),
                    expiration(tokens), mailbox, mailbox, company);
            return true;
        } catch (GmailClient.Failure failure) {
            jdbc.update("update gmail_settings set error=? where company_id=?", failure.getMessage(), company);
            if (notifications != null) {
                notifications.notifyIntegrationError(company, "GMAIL",
                        failure.authorization ? "OAUTH_CALLBACK_AUTH_FAILED" : "OAUTH_CALLBACK_FAILED",
                        failure.getMessage());
            }
            return false;
        }
    }

    @Transactional
    public Status disconnect(long company) {
        jdbc.update("""
                update gmail_settings set refresh_token=null, access_token=null, expires_at=null,
                    mailbox=null,error=null,authorization_failed=false,last_success_at=null,automatic=false where company_id=?
                """, company);
        jdbc.update("delete from gmail_oauth_states where company_id=?", company);
        return status(company);
    }

    public Status sync(long company) {
        var result = transactions.execute(tx -> synchronize(company, false));
        quotes.reconcile(company);
        return result;
    }

    @Scheduled(fixedDelay = 300000)
    void scheduled() {
        if (!schedulerEnabled()) return;
        var companies = jdbc.queryForList("""
                select company_id from gmail_settings where automatic and refresh_token is not null and not authorization_failed
                """, Long.class);
        for (long company : companies) {
            transactions.executeWithoutResult(tx -> synchronize(company, true));
            quotes.reconcile(company);
        }
    }

    private Status synchronize(long company, boolean automatic) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("select pg_try_advisory_xact_lock(?,?)",
                Boolean.class, 29001, Long.hashCode(company)))) {
            if (automatic) return status(company);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe uma consulta Gmail em andamento.");
        }
        var s = settings(company, true);
        if (s == null || s.refresh() == null || s.authorizationFailed()) {
            if (automatic) return status(company);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Conecte novamente o Gmail antes de consultar.");
        }
        if (automatic && !s.automatic()) return status(company);
        var started = OffsetDateTime.now();
        int imported = 0;
        try {
            String access = token(company, s);
            String query = "from:" + s.sender() + " {subject:orçamento subject:orcamento}";
            if (s.lastSuccess() != null) query += " after:" + s.lastSuccess().minusDays(1).toEpochSecond();
            String page = null;
            var pages = new HashSet<String>();
            do {
                var result = gmail.read(access, "messages", query, page);
                if (result == null || !result.isObject()) throw new GmailClient.Failure(false);
                for (var item : result.path("messages")) {
                    String id = item.path("id").asText("");
                    if (!id.matches("[A-Za-z0-9_-]{1,128}") || quotes.exists(company, s.mailbox(), id)) continue;
                    var message = gmail.read(access, "messages/" + id, null, null);
                    if (quotes.importMessage(company, s.mailbox(), s.sender(), id, message)) imported++;
                }
                page = result.path("nextPageToken").asText("");
                if (!page.isEmpty() && !pages.add(page)) throw new GmailClient.Failure(false);
            } while (!page.isEmpty());
            jdbc.update("""
                    update gmail_settings set last_sync_at=?,last_success_at=?,imported=?,error=null where company_id=?
                    """, started, started, imported, company);
        } catch (GmailClient.Failure failure) {
            jdbc.update("""
                    update gmail_settings set last_sync_at=?,imported=?,error=?,authorization_failed=? where company_id=?
                    """, started, imported, failure.getMessage(), failure.authorization, company);
            if (notifications != null) {
                notifications.notifyIntegrationError(company, "GMAIL",
                        failure.authorization ? "AUTHORIZATION_FAILED" : "SYNC_FAILED",
                        failure.getMessage());
            }
        }
        return status(company);
    }

    private String token(long company, Settings s) {
        if (s.access() != null && s.expires() != null && s.expires().isAfter(OffsetDateTime.now().plusSeconds(60))) {
            return decrypt(company, "access", s.access());
        }
        var tokens = tokens(company, s, "refresh_token", decrypt(company, "refresh", s.refresh()), null, null);
        String access = access(tokens);
        String refresh = tokens.path("refresh_token").asText("");
        jdbc.update("update gmail_settings set access_token=?,expires_at=?,refresh_token=coalesce(?,refresh_token) where company_id=?",
                encrypt(company, "access", access), expiration(tokens),
                refresh.isBlank() ? null : encrypt(company, "refresh", refresh), company);
        return access;
    }

    private JsonNode tokens(long company, Settings s, String grant, String value, String redirect, String verifier) {
        var result = gmail.token(decrypt(company, "id", s.id()), decrypt(company, "secret", s.secret()), grant, value, redirect, verifier);
        if (result == null || result.has("scope") && !SCOPE.equals(result.path("scope").asText())) {
            throw new GmailClient.Failure(true);
        }
        return result;
    }

    private static String access(JsonNode tokens) {
        String value = tokens.path("access_token").asText("");
        if (value.isBlank()) throw new GmailClient.Failure(true);
        return value;
    }

    private static OffsetDateTime expiration(JsonNode tokens) {
        return OffsetDateTime.now().plusSeconds(Math.clamp(tokens.path("expires_in").asLong(3600), 1, 86400));
    }

    private Settings settings(long company, boolean lock) {
        return jdbc.query("select * from gmail_settings where company_id=?" + (lock ? " for update" : ""),
                (r, n) -> new Settings(r.getString("client_id"), r.getString("client_secret"), r.getString("sender"),
                        r.getBoolean("automatic"), r.getString("refresh_token"), r.getString("access_token"),
                        r.getObject("expires_at", OffsetDateTime.class), r.getString("mailbox"),
                        r.getObject("last_sync_at", OffsetDateTime.class), r.getObject("last_success_at", OffsetDateTime.class),
                        r.getInt("imported"), r.getString("error"), r.getBoolean("authorization_failed")), company)
                .stream().findFirst().orElse(null);
    }

    private String encrypt(long c, String field, String value) { return cipher.encrypt(value, c, 0, "gmail-" + field); }
    private String decrypt(long c, String field, String value) { return cipher.decrypt(value, c, 0, "gmail-" + field); }

    private static boolean nonblank(String value) { return value != null && !value.isBlank(); }
    private static boolean validNonce(String value) { return value != null && value.matches("[A-Za-z0-9_-]{43}"); }
    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String value) { return HexFormat.of().formatHex(digest(value)); }
    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
