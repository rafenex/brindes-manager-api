package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=3")
public abstract class SupplierIntegrationSupport {

    public static final String PATH = "/api/suppliers";

    @Autowired protected TestRestTemplate http;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected CompanyRepository companyRepository;
    @Autowired protected AppUserRepository appUserRepository;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected JwtService jwtService;
    private final List<Long> companies = new ArrayList<>();

    public AuthResponse register() {
        return register(UUID.randomUUID() + "@example.test");
    }

    protected AuthResponse register(String email) {
        var owner = TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Pessoa de teste", UUID.randomUUID().toString(), email, "test-password", UserRole.ADMIN);
        companies.add(company(owner));
        return owner;
    }

    public AuthResponse asRegularUser(AuthResponse owner) {
        jdbc.update("update app_users set role = 'USER' where id = ?", owner.userId());
        return owner;
    }

    public long company(AuthResponse user) {
        return jdbc.queryForObject("select company_id from app_users where id = ?", Long.class, user.userId());
    }

    @AfterEach
    void removeFixtures() {
        for (Long id : companies) {
            jdbc.update("delete from suppliers where company_id = ?", id);
            jdbc.update("delete from app_users where company_id = ?", id);
            jdbc.update("delete from companies where id = ?", id);
        }
    }

    public <T> ResponseEntity<T> call(AuthResponse user, HttpMethod method, String path, Object body, Class<T> type) {
        var headers = new HttpHeaders();
        if (user != null) headers.setBearerAuth(user.token());
        if (method == HttpMethod.PATCH) {
            var client = new org.springframework.web.client.RestTemplate(new JdkClientHttpRequestFactory());
            client.setErrorHandler(new org.springframework.web.client.NoOpResponseErrorHandler());
            return client.exchange(http.getRootUri() + path, method, new HttpEntity<>(body, headers), type);
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), type);
    }

    public static Map<String, Object> request(String name, String type) {
        return Map.of("name", name, "integrationType", type);
    }

    public long seed(long company, String name, String type, boolean active) {
        return jdbc.queryForObject("""
                insert into suppliers(company_id, name, integration_type, active, created_at)
                values (?, ?, ?, ?, ?) returning id
                """, Long.class, company, name, type, active, LocalDateTime.now().minusMinutes(1));
    }
}
