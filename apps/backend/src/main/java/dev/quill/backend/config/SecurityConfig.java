package dev.quill.backend.config;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Spring Security configuration for the Quill backend.
 *
 * <p>Permits Actuator health/info, HMAC-verified GitHub webhooks, and (when explicitly enabled for
 * local/dev integration via {@code quill.api.public-read-enabled=true}) read-only {@code GET /api/v1/**}
 * endpoints. All non-GET API routes remain denied until user authentication is implemented.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Value("${quill.api.public-read-enabled:false}") boolean publicReadEnabled) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/webhooks/github").permitAll();
                    if (publicReadEnabled) {
                        auth.requestMatchers(HttpMethod.GET, "/api/v1/**").permitAll();
                        auth.requestMatchers(
                                HttpMethod.POST, "/api/v1/github/installations/*/repositories/select"
                        ).permitAll();
                    }
                    auth.anyRequest().denyAll();
                })
                .build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${quill.api.allowed-origins:http://localhost:3000}") String allowedOrigins) {
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !"*".equals(s))
                .toList();
        var config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        config.setAllowedHeaders(List.of("Accept", "Content-Type"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", config);

        var healthCors = new CorsConfiguration();
        healthCors.setAllowedOrigins(origins);
        healthCors.setAllowedMethods(List.of("GET", "OPTIONS"));
        healthCors.setAllowedHeaders(List.of("Accept", "Content-Type"));
        healthCors.setAllowCredentials(false);
        healthCors.setMaxAge(3600L);
        source.registerCorsConfiguration("/actuator/health", healthCors);
        source.registerCorsConfiguration("/actuator/health/**", healthCors);
        return source;
    }
}
