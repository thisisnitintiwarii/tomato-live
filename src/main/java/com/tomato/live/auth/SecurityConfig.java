package com.tomato.live.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, ApiErrors errors,
            @Value("${tomato.evaluation.enabled}") boolean evaluationEnabled) throws Exception {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("role");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);

        AuthenticationEntryPoint unauthorized = (request, response, ex) -> {
            response.setHeader("WWW-Authenticate", "Bearer");
            errors.write(response, HttpStatus.UNAUTHORIZED);
        };
        AccessDeniedHandler forbidden = (request, response, ex) -> errors.write(response, HttpStatus.FORBIDDEN);

        return http
                // Only explicit bearer headers authenticate requests. No session cookies.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errorsConfig -> errorsConfig
                        .authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .oauth2ResourceServer(server -> server
                        .authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .authorizeHttpRequests(routes -> {
                    if (evaluationEnabled) {
                        routes.requestMatchers(POST, "/api/eval/actors").permitAll();
                    }
                    routes
                        .requestMatchers(POST, "/api/auth/login", "/api/payments/webhook").permitAll()
                        .requestMatchers(GET, "/", "/actuator/health", "/docs", "/docs/**",
                                "/v3/api-docs/**", "/swagger-ui/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/riders/{id}/**").access((authentication, context) -> {
                            var principal = authentication.get();
                            boolean rider = principal.getAuthorities().stream()
                                    .anyMatch(a -> "ROLE_RIDER".equals(a.getAuthority()));
                            return new AuthorizationDecision(rider &&
                                    principal.getName().equals(context.getVariables().get("id")));
                        })
                        .requestMatchers(POST, "/api/orders", "/api/support/ask").hasRole("CUSTOMER")
                        .requestMatchers(POST, "/api/orders/{id}/status")
                                .hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
                        .requestMatchers(GET, "/api/orders/{id}/track").hasRole("CUSTOMER")
                        .requestMatchers(GET, "/api/orders/{id}").authenticated()
                        .anyRequest().denyAll();
                })
                .build();
    }
}
