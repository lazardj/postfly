package org.postfly.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * HTTP security.
 *
 * <p>For now this only draws the outer lines: the admin API requires authentication, the health
 * endpoint is public, every other actuator endpoint is closed, and everything else (the static UI
 * and the ingest endpoint, which checks signatures itself) is public. Nothing can sign in yet;
 * users, sessions and API keys arrive with the admin API.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(requests ->
                        requests.requestMatchers("/api/**")
                                .authenticated()
                                .requestMatchers("/actuator/health/**")
                                .permitAll()
                                .requestMatchers("/actuator/**")
                                .denyAll()
                                .anyRequest()
                                .permitAll())
                // Webhook senders are other servers. They have no CSRF token and need none: there
                // is no session for a forged request to ride on.
                .csrf(csrf -> csrf.ignoringRequestMatchers("/in/**"))
                // Answer 401 instead of redirecting to a login page: the callers are API clients.
                .exceptionHandling(handling ->
                        handling.authenticationEntryPoint(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    /**
     * There are no users yet. Declaring this bean also stops Spring Boot from creating a default
     * user with a generated password.
     */
    @Bean
    UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("No users exist yet");
        };
    }
}
