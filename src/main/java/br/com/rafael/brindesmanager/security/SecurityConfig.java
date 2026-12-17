package br.com.rafael.brindesmanager.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final CustomUserDetailsService userDetailsService;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/auth/register",
                                "/api/auth/login",
                                "/api/auth/forgot-password",
                                "/api/auth/reset-password",
                                "/api/auth/invitations/**",
                                "/api/public/catalog/**",
                                "/api/public/storage/**",
                                "/actuator/**",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html"
                        ).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/integrations/gmail/oauth/callback").permitAll()
                        .requestMatchers("/api/system-admin", "/api/system-admin/**").hasRole("SUPER_ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/images/managed-content", "/api/images/variant-photo/**").authenticated()
                        .requestMatchers("/api/images", "/api/images/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/integrations/gmail", "/api/integrations/gmail/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/users/**", "/api/integrations/xbz", "/api/integrations/xbz/**", "/api/integrations/loja-integrada",
                                "/api/integrations/loja-integrada/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/catalog/batch/**", "/api/catalog/*/pricing", "/api/catalog/*/loja-integrada/**", "/api/catalog/*/site-proprio/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/products", "/api/products/editor", "/api/products/seo/suggest").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/products/*", "/api/products/editor/*").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/products/*/category").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/products/*").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/products/*/instagram-posts/context").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/products/*/instagram-posts", "/api/products/*/instagram-posts/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/products/*/instagram-posts/*").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/instagram-post-scenarios", "/api/instagram-post-scenarios/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/suppliers/*/xbz", "/api/suppliers/*/xbz/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers("/api/my-site", "/api/my-site/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/company/me/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/company/me/**").hasAnyRole("ADMIN", "SUPER_ADMIN")
                        .anyRequest().authenticated()
                )
                .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        request -> request.getRequestURI().substring(request.getContextPath().length())
                                .matches("/api/users/[^/]+|/api/suppliers/[^/]+/xbz/catalog/sync"
                                        + "|/api/xbz/catalog|/api/catalog|/api/integrations/loja-integrada(?:/test)?"
                                        + "|/api/notifications(?:/.*)?|/api/system-admin(?:/.*)?|/api/images(?:/.*)?"))
                        .defaultAuthenticationEntryPointFor(new Http403ForbiddenEntryPoint(), request -> true))
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration configuration
    ) throws Exception {
        return configuration.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {

        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(
                List.of("http://localhost:4200")
        );

        configuration.setAllowedMethods(
                List.of(
                        "GET",
                        "POST",
                        "PUT",
                        "PATCH",
                        "DELETE",
                        "OPTIONS"
                )
        );

        configuration.setAllowedHeaders(
                List.of("*")
        );

        CorsConfiguration publicCatalogCors = new CorsConfiguration();
        publicCatalogCors.setAllowedOriginPatterns(
                List.of("http://localhost:*", "http://*.localhost:*", "https://*")
        );
        publicCatalogCors.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        publicCatalogCors.setAllowedHeaders(List.of("*"));

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration(
                "/api/public/catalog/**",
                publicCatalogCors
        );
        source.registerCorsConfiguration(
                "/api/public/storage/**",
                publicCatalogCors
        );
        source.registerCorsConfiguration(
                "/**",
                configuration
        );

        return source;
    }

}
