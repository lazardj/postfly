package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.common.ApiErrorResolver;
import org.postfly.common.ApiErrorWriter;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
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
class SessionAuthenticationFilterTests {

    private static final String TOKEN = "kQ3uX0yJ8mVbT1cZr5nLw9dHs2fGa7pEoIiUuYyTtRr";
    private static final SignedIn ANA =
            new SignedIn(UUID.randomUUID(), "ana@example.test", UUID.randomUUID());

    private final Sessions sessions = mock(Sessions.class);
    private final SecurityContextRepository contexts =
            new RequestAttributeSecurityContextRepository();
    private final SessionAuthenticationFilter filter =
            new SessionAuthenticationFilter(
                    sessions,
                    new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())),
                    contexts);
    private final MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/api/sources");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    /** Records who was signed in while the rest of the chain ran. */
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
    void forgetWhoWasSignedIn() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void requestWithoutACookieGoesOnAsARequestOfNobody() throws Exception {
        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).as("the request went on").isNotNull();
        assertThat(seenByTheRest).isNull();
        assertThat(contexts.containsContext(request)).isFalse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        verifyNoInteractions(sessions);
    }

    @Test
    void requestWithTheTokenOfASessionGoesOnAsARequestOfItsUser() throws Exception {
        request.setCookies(new Cookie("postfly_session", TOKEN));
        when(sessions.find(TOKEN)).thenReturn(Optional.of(ANA));

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isNotNull();
        assertThat(seenByTheRest.isAuthenticated()).isTrue();
        assertThat(seenByTheRest.getPrincipal()).isEqualTo(ANA);
        assertThat(seenByTheRest.getCredentials()).isNull();
        assertThat(seenByTheRest.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ADMIN");
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    }

    /**
     * Spring Security looks there. A signed-in request that it does not find there, it takes for a
     * new sign-in, and gives the browser a new CSRF token.
     */
    @Test
    void whoIsSignedInIsPutWhereSpringSecurityLooks() throws Exception {
        request.setCookies(new Cookie("postfly_session", TOKEN));
        when(sessions.find(TOKEN)).thenReturn(Optional.of(ANA));

        filter.doFilter(request, response, rest);

        assertThat(contexts.containsContext(request)).isTrue();
        assertThat(contexts.loadDeferredContext(request).get().getAuthentication().getPrincipal())
                .isEqualTo(ANA);
        assertThat(request.getSession(false)).as("and nowhere that outlasts the request").isNull();
    }

    @Test
    void requestWithATokenOfNoSessionGoesOnAsARequestOfNobodyAndLosesItsCookie() throws Exception {
        request.setCookies(new Cookie("postfly_session", TOKEN));
        when(sessions.find(TOKEN)).thenReturn(Optional.empty());

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isNotNull();
        assertThat(seenByTheRest).isNull();
        assertThat(contexts.containsContext(request)).isFalse();
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
                .singleElement()
                .asString()
                .startsWith("postfly_session=; Path=/; Max-Age=0;");
    }

    /**
     * A request with a key is a request of the holder of that key. A cookie next to it signs nobody
     * in and is not asked about, also not a cookie of no session, which would be cleared.
     */
    @Test
    void requestThatAnApiKeyLetInIsLeftAsItIs() throws Exception {
        ApiKeys keys = mock(ApiKeys.class);
        ApiKeyHolder ci = new ApiKeyHolder(UUID.randomUUID(), "ci");
        when(keys.find("a-key")).thenReturn(Optional.of(ci));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer a-key");
        request.setCookies(new Cookie("postfly_session", TOKEN));
        ApiKeyAuthenticationFilter keyFilter =
                new ApiKeyAuthenticationFilter(
                        keys,
                        new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())),
                        contexts);

        keyFilter.doFilter(request, response, (req, res) -> filter.doFilter(req, res, rest));

        assertThat(rest.getRequest()).isNotNull();
        assertThat(seenByTheRest.getPrincipal()).isEqualTo(ci);
        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        verifyNoInteractions(sessions);
    }

    /** No controller is reached, so the failure is answered here, in the form of the API. */
    @Test
    void failureOfTheDatabaseIsAnsweredAsAFaultAndTheRequestGoesNoFurther(CapturedOutput output)
            throws Exception {
        request.setCookies(new Cookie("postfly_session", TOKEN));
        when(sessions.find(any()))
                .thenThrow(new DataAccessResourceFailureException("no connection to " + TOKEN));

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).as("the request went no further").isNull();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"internal_error\"")
                .doesNotContain(TOKEN);
        assertThat(output.getAll())
                .contains(
                        "GET /api/sources failed. The database failed:"
                                + " DataAccessResourceFailureException")
                .doesNotContain(TOKEN);
    }
}
