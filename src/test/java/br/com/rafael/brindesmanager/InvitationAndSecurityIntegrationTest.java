package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.config.SuperAdminBootstrap;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.JwtService;
import br.com.rafael.brindesmanager.service.EmailSender;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InvitationAndSecurityIntegrationTest {

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired CompanyRepository companyRepository;
    @Autowired AppUserRepository appUserRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;

    @MockitoBean EmailSender emailSender;

    private final List<Long> companyIds = new ArrayList<>();
    private final List<String> testIps = new ArrayList<>();

    @BeforeEach
    void resetEmailMock() {
        reset(emailSender);
        doNothing().when(emailSender).sendInvitationEmail(anyString(), anyString(), any(), anyString());
    }

    @AfterEach
    void cleanup() {
        for (String ip : testIps) {
            jdbc.update("delete from login_ip_attempts where ip_address = ?", ip);
        }
        for (Long companyId : companyIds) {
            jdbc.update("delete from user_invitations where company_id = ?", companyId);
        }
        for (Long companyId : companyIds) {
            jdbc.update("delete from app_users where company_id = ?", companyId);
            jdbc.update("delete from companies where id = ?", companyId);
        }
    }

    @Test
    void disablesPublicRegisterAndDirectUserCreation() {
        var registerRes = http.postForEntity("/api/auth/register", Map.of(
                "name", "Publico",
                "companyName", "Empresa Publica",
                "email", uniqueEmail(),
                "password", "1234"
        ), String.class);
        assertThat(registerRes.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        AuthResponse admin = seedCompanyWithRole(UserRole.ADMIN, "legacy-strong-pass");
        var directCreate = call(admin.token(), HttpMethod.POST, "/api/users", Map.of(
                "name", "Direto",
                "email", uniqueEmail(),
                "password", "1234"
        ), String.class);
        assertThat(directCreate.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void superAdminCreatesCompanyAndInvitesAdminAndEnforcesPrivilegeBoundaries() {
        AuthResponse superAdmin = seedCompanyWithRole(UserRole.SUPER_ADMIN, "SuperAdmin#2026");
        AuthResponse regularAdmin = seedCompanyWithRole(UserRole.ADMIN, "LegacyPass123!");
        AuthResponse regularUser = seedUserInSameCompany(regularAdmin, UserRole.USER, "1234");

        // Unauthenticated -> 401, ADMIN/USER -> 403
        assertThat(call(null, HttpMethod.GET, "/api/system-admin/companies", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(call(regularAdmin.token(), HttpMethod.GET, "/api/system-admin/companies", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(regularAdmin.token(), HttpMethod.POST, "/api/system-admin/companies",
                Map.of("companyName", "Nao Autorizada", "adminEmail", uniqueEmail()), String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(regularUser.token(), HttpMethod.GET, "/api/system-admin/companies", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // SUPER_ADMIN creates company + invites first ADMIN
        String invitedAdminEmail = uniqueEmail();
        var created = call(superAdmin.token(), HttpMethod.POST, "/api/system-admin/companies",
                Map.of("companyName", "Nova Empresa 035", "adminEmail", invitedAdminEmail), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long newCompanyId = created.getBody().path("company").path("id").asLong();
        companyIds.add(newCompanyId);
        assertThat(created.getBody().path("invitation").path("role").asText()).isEqualTo("ADMIN");

        ArgumentCaptor<String> linkCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailSender).sendInvitationEmail(eq(invitedAdminEmail), eq("Nova Empresa 035"), eq(UserRole.ADMIN), linkCaptor.capture());
        String rawToken = extractToken(linkCaptor.getValue());

        // Inspect invitation metadata
        var metadata = http.getForEntity("/api/auth/invitations/" + rawToken, JsonNode.class);
        assertThat(metadata.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(metadata.getBody().path("email").asText()).isEqualTo(invitedAdminEmail);
        assertThat(metadata.getBody().path("role").asText()).isEqualTo("ADMIN");

        // Reject invalid password formats and mismatched confirmPassword
        assertThat(http.postForEntity("/api/auth/invitations/" + rawToken + "/accept",
                Map.of("name", "Admin Novo", "password", "123456", "confirmPassword", "123456"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity("/api/auth/invitations/" + rawToken + "/accept",
                Map.of("name", "Admin Novo", "password", "12ab", "confirmPassword", "12ab"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity("/api/auth/invitations/" + rawToken + "/accept",
                Map.of("name", "Admin Novo", "password", "1234", "confirmPassword", "4321"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // Accept invitation with valid 4-digit numeric password
        var accepted = http.postForEntity("/api/auth/invitations/" + rawToken + "/accept",
                Map.of("name", "Admin Novo", "password", "2468", "confirmPassword", "2468"), JsonNode.class);
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(accepted.getBody().path("role").asText()).isEqualTo("ADMIN");

        // Single-use: second attempt fails
        assertThat(http.postForEntity("/api/auth/invitations/" + rawToken + "/accept",
                Map.of("name", "Admin Novo", "password", "2468", "confirmPassword", "2468"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // New ADMIN can log in
        var loginRes = loginWithIp(invitedAdminEmail, "2468", uniqueIp());
        assertThat(loginRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(loginRes.getBody().role()).isEqualTo("ADMIN");
    }

    @Test
    void adminInvitesOnlyCommonUserForOwnCompanyWithResendRateLimitAndExpiration() {
        AuthResponse admin = seedCompanyWithRole(UserRole.ADMIN, "LegacyPass123!");
        AuthResponse commonUser = seedUserInSameCompany(admin, UserRole.USER, "1234");

        // USER cannot invite
        assertThat(call(commonUser.token(), HttpMethod.POST, "/api/users/invitations",
                Map.of("email", uniqueEmail()), String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // ADMIN invites USER (even if extra role/companyId fields are injected, backend forces USER + own company)
        String invitedEmail = uniqueEmail();
        var inviteRes = call(admin.token(), HttpMethod.POST, "/api/users/invitations",
                Map.of("email", invitedEmail, "role", "SUPER_ADMIN", "companyId", 999999), JsonNode.class);
        assertThat(inviteRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long inviteId = inviteRes.getBody().path("id").asLong();
        assertThat(inviteRes.getBody().path("role").asText()).isEqualTo("USER");

        ArgumentCaptor<String> linkCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailSender).sendInvitationEmail(eq(invitedEmail), anyString(), eq(UserRole.USER), linkCaptor.capture());
        String firstToken = extractToken(linkCaptor.getValue());

        // Resend within 60s cooldown -> 429
        var tooSoon = call(admin.token(), HttpMethod.POST, "/api/users/invitations/" + inviteId + "/resend", null, String.class);
        assertThat(tooSoon.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // Move created_at back 2 minutes -> resend succeeds and revokes first token
        jdbc.update("update user_invitations set created_at = ? where id = ?", LocalDateTime.now().minusMinutes(2), inviteId);
        var resent = call(admin.token(), HttpMethod.POST, "/api/users/invitations/" + inviteId + "/resend", null, JsonNode.class);
        assertThat(resent.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Old token is revoked
        assertThat(http.getForEntity("/api/auth/invitations/" + firstToken, String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // Verify expiration (> 24h)
        long newInviteId = resent.getBody().path("id").asLong();
        verify(emailSender, times(2)).sendInvitationEmail(eq(invitedEmail), anyString(), eq(UserRole.USER), linkCaptor.capture());
        String secondToken = extractToken(linkCaptor.getValue());
        jdbc.update("update user_invitations set expires_at = ? where id = ?", LocalDateTime.now().minusMinutes(1), newInviteId);
        assertThat(http.getForEntity("/api/auth/invitations/" + secondToken, String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        // Verify cross-company resend rejection & 5-sends-per-24h limit
        AuthResponse otherAdmin = seedCompanyWithRole(UserRole.ADMIN, "LegacyPass123!");
        assertThat(call(otherAdmin.token(), HttpMethod.POST, "/api/users/invitations/" + newInviteId + "/resend", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        for (int send = 3; send <= 5; send++) {
            jdbc.update("update user_invitations set created_at = ? where lower(email) = lower(?)",
                    LocalDateTime.now().minusMinutes(2), invitedEmail);
            assertThat(call(admin.token(), HttpMethod.POST, "/api/users/invitations/" + newInviteId + "/resend", null, JsonNode.class).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        jdbc.update("update user_invitations set created_at = ? where lower(email) = lower(?)",
                LocalDateTime.now().minusMinutes(2), invitedEmail);
        assertThat(call(admin.token(), HttpMethod.POST, "/api/users/invitations/" + newInviteId + "/resend", null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void enforcesProgressiveAccountLockoutIpRateLimitAndPreservesExistingAccounts() {
        // Existing account with legacy > 4-char alphanumeric password continues logging in
        AuthResponse legacyUser = seedCompanyWithRole(UserRole.ADMIN, "SenhaAntiga#2025");
        String ip1 = uniqueIp();
        assertThat(loginWithIp(legacyUser.email(), "SenhaAntiga#2025", ip1).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 5 consecutive wrong attempts from DIFFERENT IPs lock the account (distributed attack against 1 account)
        for (int i = 0; i < 5; i++) {
            assertThat(loginWithIp(legacyUser.email(), "wrong-pass", uniqueIp()).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        // 6th attempt (even with right password and new IP) -> 429
        assertThat(loginWithIp(legacyUser.email(), "SenhaAntiga#2025", uniqueIp()).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // Expire lockout -> successful login resets lockout counters
        jdbc.update("update app_users set locked_until = ? where id = ?", LocalDateTime.now().minusMinutes(1), legacyUser.userId());
        assertThat(loginWithIp(legacyUser.email(), "SenhaAntiga#2025", uniqueIp()).getStatusCode()).isEqualTo(HttpStatus.OK);
        Integer lockoutLevel = jdbc.queryForObject("select lockout_level from app_users where id = ?", Integer.class, legacyUser.userId());
        assertThat(lockoutLevel).isZero();

        // Distributed attack from 1 IP across 20 different emails -> 21st attempt returns 429
        String attackerIp = uniqueIp();
        for (int i = 0; i < 20; i++) {
            assertThat(loginWithIp("unknown-" + i + "-" + UUID.randomUUID() + "@example.test", "0000", attackerIp).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        assertThat(loginWithIp(legacyUser.email(), "SenhaAntiga#2025", attackerIp).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void validatesSuperAdminStrongPasswordRuleAndProtectsSuperAdminFromAdminEdits() {
        assertThatThrownBy(() -> SuperAdminBootstrap.validateSuperAdminPassword("1234"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SuperAdminBootstrap.validateSuperAdminPassword("12345"))
                .isInstanceOf(IllegalStateException.class);
        SuperAdminBootstrap.validateSuperAdminPassword("SenhaForte123");

        AuthResponse superAdmin = seedCompanyWithRole(UserRole.SUPER_ADMIN, "SuperAdmin#2026");
        AuthResponse sameCompanyAdmin = seedUserInSameCompany(superAdmin, UserRole.ADMIN, "1234");
        assertThat(call(sameCompanyAdmin.token(), HttpMethod.DELETE, "/api/users/" + superAdmin.userId(), null, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(sameCompanyAdmin.token(), HttpMethod.PUT, "/api/users/" + superAdmin.userId(),
                Map.of("name", "Tentativa", "email", superAdmin.email()), String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(UserRole.class)
    void resetsPasswordWithoutChangingIdentity(UserRole role) {
        var account = seedCompanyWithRole(role, "LegacyPass123!");
        var company = companyIds.get(0);
        var generic = http.postForEntity("/api/auth/forgot-password", Map.of("email", uniqueEmail()), String.class);
        var request = http.postForEntity("/api/auth/forgot-password",
                Map.of("email", " " + account.email().toUpperCase(java.util.Locale.ROOT) + " "), String.class);
        assertThat(request.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(generic.getStatusCode()).isEqualTo(request.getStatusCode());
        assertThat(generic.getBody()).isEqualTo(request.getBody());
        var link = ArgumentCaptor.forClass(String.class);
        verify(emailSender, timeout(5000)).sendPasswordResetEmail(eq(account.email()), link.capture());
        assertThat(link.getValue()).startsWith("http://localhost:4200/redefinir-senha#");
        String token = link.getValue().split("#")[1];
        assertThat(jdbc.queryForObject("select token_hash from password_resets where user_id = ?",
                String.class, account.userId())).isEqualTo(
                br.com.rafael.brindesmanager.service.InvitationService.hashToken(token));
        String password = role == UserRole.SUPER_ADMIN ? "Nova#Senha" : "7890";
        String wrong = role == UserRole.SUPER_ADMIN ? "7890" : "Nova#Senha";
        assertThat(resetPassword(token, wrong, wrong)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resetPassword(token, password, wrong)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resetPassword(token, password, password)).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(resetPassword(token, password, password)).isEqualTo(HttpStatus.BAD_REQUEST);
        var saved = appUserRepository.findByEmailIgnoreCase(account.email()).orElseThrow();
        assertThat(saved.getCompany().getId()).isEqualTo(company);
        assertThat(saved.getRole()).isEqualTo(role);
        assertThat(passwordEncoder.matches("LegacyPass123!", saved.getPassword())).isFalse();
        assertThat(loginWithIp(account.email(), password, "127.0.0.1").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void limitsDeliveryAndRejectsReplacedAndExpiredLinks() {
        var account = seedCompanyWithRole(UserRole.USER, "1234");
        for (int i = 0; i < 4; i++) {
            assertThat(http.postForEntity("/api/auth/forgot-password", Map.of("email", account.email()),
                    String.class).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        var links = ArgumentCaptor.forClass(String.class);
        verify(emailSender, timeout(5000).times(3)).sendPasswordResetEmail(eq(account.email()), links.capture());
        assertThat(resetPassword(links.getAllValues().get(0).split("#")[1], "6789", "6789"))
                .isEqualTo(HttpStatus.BAD_REQUEST);
        jdbc.update("update password_resets set expires_at = now() where user_id = ?", account.userId());
        assertThat(resetPassword(links.getValue().split("#")[1], "6789", "6789")).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(emailSender, times(3)).sendPasswordResetEmail(eq(account.email()), anyString());
    }

    @Test
    void onlyOneConcurrentResetCanSucceed() throws Exception {
        var account = seedCompanyWithRole(UserRole.ADMIN, "1234");
        http.postForEntity("/api/auth/forgot-password", Map.of("email", account.email()), String.class);
        var link = ArgumentCaptor.forClass(String.class);
        verify(emailSender, timeout(5000)).sendPasswordResetEmail(eq(account.email()), link.capture());
        String token = link.getValue().split("#")[1];
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> resetPassword(token, "5678", "5678"));
            var second = pool.submit(() -> resetPassword(token, "6789", "6789"));
            assertThat(List.of(first.get(), second.get()))
                    .containsExactlyInAnyOrder(HttpStatus.NO_CONTENT, HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void failedDeliveryRevokesTokenWithoutDisclosingAccount() {
        var account = seedCompanyWithRole(UserRole.USER, "1234");
        doThrow(new IllegalStateException()).when(emailSender).sendPasswordResetEmail(anyString(), anyString());
        var result = http.postForEntity("/api/auth/forgot-password", Map.of("email", account.email()), String.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(emailSender, timeout(5000)).sendPasswordResetEmail(eq(account.email()), anyString());
        org.awaitility.Awaitility.await().untilAsserted(() ->
                assertThat(jdbc.queryForObject("select count(*) from password_resets where user_id = ?",
                        Integer.class, account.userId())).isZero());
    }

    @Test
    void sendsOnlyForActiveConfirmedAccountsAndRechecksBeforeReset() {
        var inactive = seedCompanyWithRole(UserRole.USER, "1234");
        var pending = seedCompanyWithRole(UserRole.ADMIN, "1234");
        var active = seedCompanyWithRole(UserRole.USER, "1234");
        jdbc.update("update app_users set active = false where id = ?", inactive.userId());
        jdbc.update("update app_users set email_confirmed = false where id = ?", pending.userId());
        for (var account : List.of(inactive, pending, active)) {
            assertThat(http.postForEntity("/api/auth/forgot-password", Map.of("email", account.email()),
                    String.class).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        var link = ArgumentCaptor.forClass(String.class);
        verify(emailSender, timeout(5000)).sendPasswordResetEmail(eq(active.email()), link.capture());
        verifyNoMoreInteractions(emailSender);
        jdbc.update("update app_users set active = false where id = ?", active.userId());
        assertThat(resetPassword(link.getValue().split("#")[1], "6789", "6789")).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void resendUsesConfiguredRecipientAndLink() {
        var builder = org.springframework.web.client.RestClient.builder().baseUrl("https://mail.example.org");
        var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
        String link = "https://panel.example.org/redefinir-senha#abc";
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo(
                        "https://mail.example.org/emails"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath(
                        "$.to[0]").value("recipient@example.org"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath(
                        "$.html").value(org.hamcrest.Matchers.containsString(link)))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess());
        new br.com.rafael.brindesmanager.service.ResendEmailSender(builder.build(), "test", "mail@example.org")
                .sendPasswordResetEmail("recipient@example.org", link);
        server.verify();
    }

    private HttpStatusCode resetPassword(String token, String password, String confirm) {
        return http.postForEntity("/api/auth/reset-password", Map.of("token", token, "password", password,
                "confirmPassword", confirm), String.class).getStatusCode();
    }

    private AuthResponse seedCompanyWithRole(UserRole role, String rawPassword) {
        AuthResponse auth = TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Usuario " + role, "Empresa " + UUID.randomUUID(), uniqueEmail(), rawPassword, role);
        Long companyId = jdbc.queryForObject("select company_id from app_users where id = ?", Long.class, auth.userId());
        companyIds.add(companyId);
        return auth;
    }

    private AuthResponse seedUserInSameCompany(AuthResponse admin, UserRole role, String rawPassword) {
        Long companyId = jdbc.queryForObject("select company_id from app_users where id = ?", Long.class, admin.userId());
        var company = companyRepository.findById(companyId).orElseThrow();
        return TestAuthSupport.seedUserInCompany(
                appUserRepository, passwordEncoder, jwtService, company,
                "Colaborador", uniqueEmail(), rawPassword, role);
    }

    private ResponseEntity<AuthResponse> loginWithIp(String email, String password, String ip) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Forwarded-For", ip);
        return http.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", email, "password", password), headers), AuthResponse.class);
    }

    private <T> ResponseEntity<T> call(String token, HttpMethod method, String path, Object body, Class<T> type) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (body != null) {
            headers.setContentType(MediaType.APPLICATION_JSON);
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), type);
    }

    private String extractToken(String link) {
        return link.substring(link.lastIndexOf('/') + 1);
    }

    private String uniqueEmail() {
        return "test-" + UUID.randomUUID() + "@example.test";
    }

    private String uniqueIp() {
        String ip = "198.51.100." + Math.abs(UUID.randomUUID().hashCode() % 250 + 1) + "-" + UUID.randomUUID().toString().substring(0, 6);
        testIps.add(ip);
        return ip;
    }
}
