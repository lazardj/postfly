package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.common.ApiErrorResolver;
import org.postfly.common.ApiErrorWriter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.InvalidCsrfTokenException;
import org.springframework.security.web.csrf.MissingCsrfTokenException;
import tools.jackson.databind.json.JsonMapper;

class ApiRefusalsTests {

    private static final String SECRET = "s3cret-that-must-stay-out";

    private final ApiRefusals refusals =
            new ApiRefusals(new ApiErrorWriter(JsonMapper.builder().build()));
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/x");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    void requestOfNobodyWhoIsSignedInIs401() throws Exception {
        refusals.commence(request, response, new InsufficientAuthenticationException("no"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"unauthenticated\","
                                + "\"message\":\"Sign in to use the API.\",\"details\":{}}}");
    }

    /**
     * Every {@code 401} has to say how to get in. A browser asks nobody for a password on seeing
     * this scheme, as it would for {@code Basic}.
     */
    @Test
    void requestOfNobodyIsToldThatAKeyInTheHeaderGetsIn() throws Exception {
        refusals.commence(request, response, new InsufficientAuthenticationException("no"));

        assertThat(response.getHeaders(HttpHeaders.WWW_AUTHENTICATE)).containsExactly("Bearer");
    }

    /** Why a sign-in failed is for the log of whoever checks it, not for the caller. */
    @Test
    void wordsOfAFailedSignInAreNotRepeated() throws Exception {
        refusals.commence(request, response, new BadCredentialsException(SECRET));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
    }

    @Test
    void requestWithoutACsrfTokenIs403AndSaysHowToSendOne() throws Exception {
        refusals.handle(request, response, new MissingCsrfTokenException(null));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"csrf_token_invalid\",\"message\":\"The request has"
                                + " no valid CSRF token. Send the value of the cookie XSRF-TOKEN in"
                                + " the header X-XSRF-TOKEN.\",\"details\":{}}}");
    }

    @Test
    void requestWithAWrongCsrfTokenIs403AndNeitherTokenIsRepeated() throws Exception {
        DefaultCsrfToken expected = new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", SECRET);

        refusals.handle(
                request, response, new InvalidCsrfTokenException(expected, "sent-" + SECRET));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"csrf_token_invalid\"")
                .doesNotContain(SECRET);
    }

    /** Telling such a caller to send a CSRF token would send them looking in the wrong place. */
    @Test
    void otherDenialIs403WithoutAWordAboutCsrfAndWithoutItsOwnWords() throws Exception {
        refusals.handle(request, response, new AccessDeniedException(SECRET));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"forbidden\",\"message\":\"You are not allowed to do"
                                + " this.\",\"details\":{}}}");
    }

    /** The holder of a key learns that the key is the reason, and what it takes instead. */
    @Test
    void denialOfARequestThatAnApiKeyLetInSaysThatItTakesAUser() throws Exception {
        asARequestThatAnApiKeyLetIn(
                (req, res) -> refusals.handle(request, response, new AccessDeniedException("")));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"forbidden\",\"message\":\"An API key cannot do"
                                + " this. It takes a user who is signed in.\",\"details\":{}}}");
    }

    /** A refusal for the CSRF token is about the token, whoever sent the request. */
    @Test
    void csrfRefusalStaysOneAlsoForARequestThatAnApiKeyLetIn() throws Exception {
        asARequestThatAnApiKeyLetIn((req, res) ->
                refusals.handle(request, response, new MissingCsrfTokenException(null)));

        assertThat(response.getContentAsString()).contains("\"code\":\"csrf_token_invalid\"");
    }

    /** Runs the rest the way it runs for a request that an API key let in. */
    private void asARequestThatAnApiKeyLetIn(FilterChain rest) throws Exception {
        ApiKeys keys = mock(ApiKeys.class);
        when(keys.find("a-key")).thenReturn(Optional.of(new ApiKeyHolder(UUID.randomUUID(), "ci")));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer a-key");
        ApiKeyAuthenticationFilter keyFilter =
                new ApiKeyAuthenticationFilter(
                        keys,
                        new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())),
                        new RequestAttributeSecurityContextRepository());
        try {
            keyFilter.doFilter(request, response, rest);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
