package org.postfly.auth;

import org.postfly.common.ApiBodyLimitFilter;
import org.postfly.common.ApiErrorResolver;
import org.postfly.common.ApiQueryFilter;
import org.postfly.metrics.MetricsToken;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRepository;

/**
 * HTTP security. Postfly has three kinds of URL, and each kind has its own rules:
 *
 * <ul>
 *   <li>{@code /in/**} takes webhooks from other servers. It is public, and the ingest endpoint
 *       checks signatures itself.
 *   <li>{@code /api/**} is the admin API. It needs a signed-in user, apart from the few requests
 *       that lead to a sign-in.
 *   <li>Everything else: the files of the web UI, which are public, and the actuator, of which only
 *       the health check is open, and the metrics to the token of the metrics ({@link
 *       MetricsToken}).
 * </ul>
 *
 * <p>None of them starts a servlet session. A user is signed in by a session of Postfly's own,
 * which is a row in the database (see {@link Sessions}). A program is let in by an API key (see
 * {@link ApiKeys}).
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    static final String CSRF_COOKIE = "XSRF-TOKEN";
    static final String CSRF_HEADER = "X-XSRF-TOKEN";

    /** What the API answers without a sign-in: the requests that lead to one, and the way out. */
    static final String[] PUBLIC_API = {
        "/api/auth/session", "/api/auth/setup", "/api/auth/login", "/api/auth/logout"
    };

    /**
     * What takes a signed-in user and no API key: the API keys themselves. A key that could create
     * keys would outlive its own revocation, in the keys that it created.
     */
    static final String FOR_USERS_ONLY = "/api/api-keys/**";

    @Bean
    @Order(1)
    SecurityFilterChain ingestSecurity(HttpSecurity http) throws Exception {
        return withoutServletSession(http.securityMatcher("/in/**"))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                // Webhook senders are other servers. They have no CSRF token and need none: no
                // cookie signs them in, so there is nothing for a forged request to ride on.
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * CSRF protection follows Spring Security's advice for single-page apps: the token is in a
     * cookie that the web app can read, and the app sends it back in a header. A page of another
     * site can make the browser send the cookie, but it cannot read it, so it cannot set the
     * header. Every answer of the API to a browser without the cookie sets one.
     *
     * <p>The requests that lead to a sign-in are protected too. Otherwise a page of another site
     * could set up a new instance that the visitor's browser can reach, with a password of its own
     * choosing.
     *
     * <p>A request that an API key let in is left out. No cookie lets it in, and a page of another
     * site cannot make a browser send the header that holds the key.
     */
    @Bean
    @Order(2)
    SecurityFilterChain apiSecurity(
            HttpSecurity http,
            CsrfTokenRepository csrfTokens,
            ApiRefusals refusals,
            Sessions sessions,
            ApiKeys keys,
            ApiErrorResolver errors,
            TrustedProxies proxies)
            throws Exception {
        // Who a request is signed in as is kept for that request and no longer.
        SecurityContextRepository signedIn = new RequestAttributeSecurityContextRepository();
        return withoutServletSession(http.securityMatcher("/api/**"))
                // Spring Security must look where the filter below puts the user. Where it finds
                // a signed-in request that it knows nothing about, it takes it for a new sign-in,
                // and gives the browser a new CSRF token: that would be with every request.
                .securityContext(context -> context.securityContextRepository(signedIn))
                // First of all, so that nothing reads a body that is too large.
                .addFilterBefore(new ApiBodyLimitFilter(errors), CsrfFilter.class)
                // Before anything asks for a parameter of the request, which the CSRF check
                // does: from here on, the parameters are those that Postfly read itself.
                .addFilterBefore(new ApiQueryFilter(errors), CsrfFilter.class)
                // Before the CSRF check, which sets a cookie: the cookie must be Secure when the
                // request reached the proxy over HTTPS.
                .addFilterBefore(new ForwardedRequestFilter(proxies), CsrfFilter.class)
                // Before the CSRF check as well, which has to know whether a key let the
                // request in.
                .addFilterBefore(
                        new ApiKeyAuthenticationFilter(keys, errors, signedIn), CsrfFilter.class)
                .authorizeHttpRequests(requests ->
                        requests.requestMatchers(PUBLIC_API)
                                .permitAll()
                                .requestMatchers(FOR_USERS_ONLY)
                                .hasAuthority(SessionAuthenticationFilter.ROLE)
                                .anyRequest()
                                .authenticated())
                .addFilterBefore(
                        new SessionAuthenticationFilter(sessions, errors, signedIn),
                        AnonymousAuthenticationFilter.class)
                .csrf(csrf ->
                        csrf.spa()
                                .csrfTokenRepository(csrfTokens)
                                .ignoringRequestMatchers(ApiKeyAuthenticationFilter::letInByKey))
                // A JSON answer instead of a redirect to a login page: the callers are programs.
                .exceptionHandling(handling ->
                        handling.authenticationEntryPoint(refusals).accessDeniedHandler(refusals))
                .build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain otherSecurity(
            HttpSecurity http, CsrfTokenRepository csrfTokens, MetricsToken metricsToken)
            throws Exception {
        return withoutServletSession(http)
                .authorizeHttpRequests(requests ->
                        requests.requestMatchers("/actuator/health/**")
                                .permitAll()
                                .requestMatchers("/actuator/prometheus")
                                .access(byTheToken(metricsToken))
                                .requestMatchers("/actuator/**")
                                .denyAll()
                                .anyRequest()
                                .permitAll())
                // Nothing here changes anything yet. Whatever is added later is protected from
                // the start. Unlike the API, reading here sets no cookie: some of these answers
                // are files that a proxy may keep and hand to other visitors.
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens))
                .exceptionHandling(handling ->
                        handling.authenticationEntryPoint(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    /**
     * Lets a request in by the token of the metrics in its {@code Authorization} header, and by
     * nothing else: neither a sign-in nor an API key reads the metrics.
     */
    private static AuthorizationManager<RequestAuthorizationContext> byTheToken(
            MetricsToken token) {
        return (authentication, context) ->
                new AuthorizationDecision(
                        token.opens(context.getRequest().getHeader(HttpHeaders.AUTHORIZATION)));
    }

    /**
     * The CSRF token lives in a cookie and nowhere else. JavaScript must be able to read it, so it
     * is not {@code HttpOnly}. It is {@code Secure} when the request came over HTTPS.
     */
    @Bean
    CsrfTokenRepository csrfTokens() {
        CookieCsrfTokenRepository cookie = CookieCsrfTokenRepository.withHttpOnlyFalse();
        cookie.setCookieName(CSRF_COOKIE);
        cookie.setHeaderName(CSRF_HEADER);
        cookie.setCookieCustomizer(customizer -> customizer.sameSite("Lax"));
        return cookie;
    }

    /**
     * Spring Security would otherwise keep things in a servlet session: who is signed in, and the
     * page that someone wanted before being sent to sign in. Postfly keeps its sessions in the
     * database, so that they outlast a restart, and it has no login page to send anyone to.
     */
    private static HttpSecurity withoutServletSession(HttpSecurity http) throws Exception {
        return http.sessionManagement(
                        sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable());
    }

    /**
     * Nothing asks this for a user. Declaring the bean stops Spring Boot from creating a default
     * user with a generated password.
     */
    @Bean
    UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("Users are not looked up here");
        };
    }
}
