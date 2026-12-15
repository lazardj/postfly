package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.common.ApiErrorResolver;
import org.postfly.common.ApiErrorWriter;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class ApiKeyAuthenticationFilterTests {

    private static final String KEY = "pf_" + "aB3".repeat(14) + "z";
    private static final ApiKeyHolder CI = new ApiKeyHolder(UUID.randomUUID(), "ci");
    private static final String INVALID_KEY_ANSWER =
            "{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"The API key is not valid. It"
                    + " may have been revoked.\",\"details\":{}}}";

    private final ApiKeys keys = mock(ApiKeys.class);
    private final SecurityContextRepository contexts =
            new RequestAttributeSecurityContextRepository();
    private final ApiKeyAuthenticationFilter filter =
            new ApiKeyAuthenticationFilter(
                    keys,
                    new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())),
                    contexts);
    private final MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/api/sources");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    /** Records who the request came from while the rest of the chain ran. */
    private Authentication seenByTheRest;

    private final MockFilterChain rest =
            new MockFilterChain() {
                @Override
                public void doFilter(
                        jakarta.servlet.ServletRequest request,
                        jakarta.servlet.ServletResponse response)
                        throws java.io.IOException, jakarta.servlet.ServletException {
                    seenByTheRest = SecurityContextHolder.getContext().getAuthentication();
                    super.doFilter(request, response);
                }
            };

    @AfterEach
    void forgetWhoWasLetIn() {
        SecurityContextHolder.clearContext();
    }

    // No key

    @Test
    void requestWithoutTheHeaderGoesOnUntouched() throws Exception {
        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).as("the request went on").isNotNull();
        assertThat(seenByTheRest).isNull();
        assertThat(contexts.containsContext(request)).isFalse();
        assertThat(ApiKeyAuthenticationFilter.letInByKey(request)).isFalse();
        assertThat(response.getHeaderNames()).isEmpty();
        verifyNoInteractions(keys);
    }

    /** A proxy in front of Postfly may ask for a password of its own and pass the header on. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Basic YW5hOnNlY3JldA==",
                "Digest username=\"ana\"",
                "Token abc",
                "Bearerpf_abc",
                "BearerToken abc",
                "",
                "   ",
            })
    void headerOfAnotherSchemeIsNoKeyAndTheRequestGoesOnUntouched(String authorization)
            throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, authorization);

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isNotNull();
        assertThat(seenByTheRest).isNull();
        assertThat(ApiKeyAuthenticationFilter.letInByKey(request)).isFalse();
        verifyNoInteractions(keys);
    }

    // A key that is right

    @Test
    void requestWithAKeyGoesOnAsARequestOfItsHolder() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(KEY)).thenReturn(Optional.of(CI));

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isNotNull();
        assertThat(seenByTheRest.isAuthenticated()).isTrue();
        assertThat(seenByTheRest.getPrincipal()).isEqualTo(CI);
        assertThat(seenByTheRest.getCredentials()).as("the key is not kept").isNull();
        assertThat(seenByTheRest.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_API_KEY");
        assertThat(response.getHeaderNames()).isEmpty();
    }

    /** The CSRF check and the session filter ask this. */
    @Test
    void requestThatAKeyLetInSaysSo() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(KEY)).thenReturn(Optional.of(CI));

        filter.doFilter(request, response, rest);

        assertThat(ApiKeyAuthenticationFilter.letInByKey(request)).isTrue();
    }

    @Test
    void holderIsPutWhereSpringSecurityLooks() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(KEY)).thenReturn(Optional.of(CI));

        filter.doFilter(request, response, rest);

        assertThat(contexts.containsContext(request)).isTrue();
        assertThat(contexts.loadDeferredContext(request).get().getAuthentication().getPrincipal())
                .isEqualTo(CI);
        assertThat(request.getSession(false)).as("and nowhere that outlasts the request").isNull();
    }

    /** The name of the scheme is the same in any case, and spaces around the key are not it. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Bearer %s",
                "bearer %s",
                "BEARER %s",
                "bEaReR %s",
                "Bearer    %s",
                "  Bearer %s",
                "Bearer %s  ",
            })
    void schemeIsReadInAnyCaseAndSpacesAroundTheKeyAreLeftOut(String authorization)
            throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, authorization.formatted(KEY));
        when(keys.find(KEY)).thenReturn(Optional.of(CI));

        filter.doFilter(request, response, rest);

        verify(keys).find(KEY);
        assertThat(seenByTheRest.getPrincipal()).isEqualTo(CI);
    }

    /** The key decides alone. This filter does not look at cookies at all. */
    @Test
    void sessionCookieNextToAKeyChangesNothing() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        request.setCookies(
                new Cookie("postfly_session", "kQ3uX0yJ8mVbT1cZr5nLw9dHs2fGa7pEoIiUuYy"));
        when(keys.find(KEY)).thenReturn(Optional.of(CI));

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest.getPrincipal()).isEqualTo(CI);
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    // A key that is wrong

    @Test
    void requestWithAKeyThatLetsNobodyInIsAnswered401AndGoesNoFurther() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(KEY)).thenReturn(Optional.empty());

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).as("the request went no further").isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getContentAsString()).isEqualTo(INVALID_KEY_ANSWER);
        assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .isEqualTo("Bearer error=\"invalid_token\"");
        assertThat(contexts.containsContext(request)).isFalse();
        assertThat(ApiKeyAuthenticationFilter.letInByKey(request)).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    /** Whoever sends the header means to come in by a key, so the answer is about the key. */
    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "bearer    ", "Bearer not-a-key", "Bearer a b"})
    void whateverIsSentInThePlaceOfAKeyIsAskedAbout(String authorization) throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        when(keys.find(any())).thenReturn(Optional.empty());

        filter.doFilter(request, response, rest);

        String sent = authorization.strip().substring("Bearer".length()).strip();
        verify(keys).find(sent);
        assertThat(rest.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).isEqualTo(INVALID_KEY_ANSWER);
    }

    @Test
    void answerDoesNotRepeatWhatWasSent() throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(KEY)).thenReturn(Optional.empty());

        filter.doFilter(request, response, rest);

        assertThat(response.getContentAsString()).doesNotContain(KEY).doesNotContain("aB3");
        assertThat(response.getHeaderNames())
                .allSatisfy(name -> assertThat(response.getHeader(name)).doesNotContain("aB3"));
    }

    /** No controller is reached, so the failure is answered here, in the form of the API. */
    @Test
    void failureOfTheDatabaseIsAnsweredAsAFaultAndTheRequestGoesNoFurther(CapturedOutput output)
            throws Exception {
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + KEY);
        when(keys.find(any()))
                .thenThrow(new DataAccessResourceFailureException("no connection for " + KEY));

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).as("the request went no further").isNull();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"internal_error\"")
                .doesNotContain(KEY);
        assertThat(ApiKeyAuthenticationFilter.letInByKey(request)).isFalse();
        assertThat(output.getAll())
                .contains(
                        "GET /api/sources failed. The database failed:"
                                + " DataAccessResourceFailureException")
                .doesNotContain(KEY);
    }
}
