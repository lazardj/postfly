package org.postfly.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.postfly.common.ApiErrorResolver;
import org.postfly.common.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Lets a request in by its API key: {@code Authorization: Bearer pf_...}.
 *
 * <p>A request that sends such a header is answered by its key alone. With a key that is right it
 * goes on as a request of the holder of that key, and its session cookie, if it has one, counts for
 * nothing. With anything else in the place of the key it is answered {@code 401} here, whatever it
 * asks for. A request without the header goes on untouched.
 *
 * <p>This runs before the CSRF check, which leaves out the requests that a key let in (see {@link
 * #letInByKey}). A page of another site cannot make a browser send this header, so there is nothing
 * for a forged request to ride on.
 *
 * <p>Like {@link SessionAuthenticationFilter}, this is not a bean on purpose.
 */
final class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    /**
     * The request sent a key that lets nobody in: it is no key, an unknown one or a revoked one.
     */
    static final String INVALID_KEY = "invalid_api_key";

    static final String INVALID_KEY_MESSAGE = "The API key is not valid. It may have been revoked.";

    /** What a request with a key may do is decided by this, apart from the role of a user. */
    static final String ROLE = "ROLE_API_KEY";

    /** The challenge of a {@code 401} for a key that is wrong, as RFC 6750 words it. */
    static final String INVALID_TOKEN_CHALLENGE = "Bearer error=\"invalid_token\"";

    private static final List<SimpleGrantedAuthority> API_KEY =
            List.of(new SimpleGrantedAuthority(ROLE));

    /** The name of the scheme in any case, then nothing, or spaces and what was sent as the key. */
    private static final Pattern BEARER =
            Pattern.compile("Bearer(?: +(.*))?", Pattern.CASE_INSENSITIVE);

    private static final String LET_IN = ApiKeyAuthenticationFilter.class.getName() + ".letIn";

    private final ApiKeys keys;
    private final ApiErrorResolver errors;
    private final SecurityContextRepository contexts;

    /**
     * @param contexts where Spring Security looks up who a request comes from. It must be the one
     *     that the rules of the API name, and it must keep nothing beyond the request.
     */
    ApiKeyAuthenticationFilter(
            ApiKeys keys, ApiErrorResolver errors, SecurityContextRepository contexts) {
        this.keys = keys;
        this.errors = errors;
        this.contexts = contexts;
    }

    /** Whether this filter let the request in by its key. */
    static boolean letInByKey(HttpServletRequest request) {
        return request.getAttribute(LET_IN) != null;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<String> sent = sentAsKey(request);
        if (sent.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        Optional<ApiKeyHolder> holder;
        try {
            holder = keys.find(sent.get());
        } catch (RuntimeException e) {
            // The database could not be asked. No controller is reached, so the error is
            // answered from here, in the form of the API.
            errors.resolveException(request, response, null, e);
            return;
        }
        if (holder.isEmpty()) {
            errors.resolveException(request, response, null, invalidKey());
            return;
        }
        letIn(holder.get(), request, response);
        chain.doFilter(request, response);
    }

    /**
     * What the request sent in the place of a key, which may be anything, also nothing. Empty if
     * the request has no {@code Authorization} header of the scheme {@code Bearer}.
     */
    private static Optional<String> sentAsKey(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null) {
            return Optional.empty();
        }
        Matcher bearer = BEARER.matcher(authorization.strip());
        if (!bearer.matches()) {
            return Optional.empty();
        }
        String sent = bearer.group(1);
        return Optional.of(sent == null ? "" : sent);
    }

    private void letIn(
            ApiKeyHolder holder, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication =
                UsernamePasswordAuthenticationToken.authenticated(holder, null, API_KEY);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        // Spring Security finds the holder here for the rest of the request.
        contexts.saveContext(context, request, response);
        request.setAttribute(LET_IN, Boolean.TRUE);
    }

    /** One answer for everything that is not a key in use, so that it tells nothing apart. */
    private static ApiException invalidKey() {
        return new ApiException(
                HttpStatus.UNAUTHORIZED,
                INVALID_KEY,
                INVALID_KEY_MESSAGE,
                Map.of(),
                Map.of(HttpHeaders.WWW_AUTHENTICATE, INVALID_TOKEN_CHALLENGE));
    }
}
