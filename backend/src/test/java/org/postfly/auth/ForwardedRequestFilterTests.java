package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ForwardedRequestFilterTests {

    private static final String PROXY = "10.0.0.1";
    private static final String CLIENT = "203.0.113.9";

    private final ForwardedRequestFilter filter =
            new ForwardedRequestFilter(TrustedProxies.parse("10.0.0.0/8"));
    private final MockHttpServletRequest request =
            new MockHttpServletRequest("GET", "/api/auth/session");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain rest = new MockFilterChain();

    @Test
    void requestFromAProxyLooksLikeTheRequestThatTheClientSent() throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", CLIENT);
        request.addHeader("X-Forwarded-Proto", "https");

        filter.doFilter(request, response, rest);

        HttpServletRequest seen = seenByTheRest();
        assertThat(seen.getRemoteAddr()).isEqualTo(CLIENT);
        assertThat(seen.getRemoteHost()).isEqualTo(CLIENT);
        assertThat(seen.isSecure()).isTrue();
        assertThat(seen.getScheme()).isEqualTo("https");
    }

    @Test
    void headersOfTheRequestStayAsTheyCame() throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "198.51.100.7, " + CLIENT);
        request.addHeader("X-Forwarded-Proto", "https");

        filter.doFilter(request, response, rest);

        HttpServletRequest seen = seenByTheRest();
        assertThat(Collections.list(seen.getHeaders("X-Forwarded-For")))
                .containsExactly("198.51.100.7, " + CLIENT);
        assertThat(seen.getHeader("X-Forwarded-Proto")).isEqualTo("https");
        assertThat(request.getRemoteAddr()).as("the request underneath").isEqualTo(PROXY);
        assertThat(request.isSecure()).isFalse();
    }

    /** Anyone can send these headers. Believing them would let a client choose its address. */
    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.9", "127.0.0.1", "11.0.0.1", "9.255.255.255", "::1"})
    void requestFromAnyoneElseIsLeftAsItIs(String peer) throws Exception {
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Forwarded-Proto", "https");

        filter.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isSameAs(request);
        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(peer);
        assertThat(seenByTheRest().isSecure()).isFalse();
        assertThat(seenByTheRest().getScheme()).isEqualTo("http");
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.0.0.1", "::1", "172.17.0.1"})
    void withoutAListNobodyIsBelieved(String peer) throws Exception {
        ForwardedRequestFilter off = new ForwardedRequestFilter(TrustedProxies.parse(""));
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", CLIENT);
        request.addHeader("X-Forwarded-Proto", "https");

        off.doFilter(request, response, rest);

        assertThat(rest.getRequest()).isSameAs(request);
        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(peer);
        assertThat(seenByTheRest().isSecure()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "https, true",
        "HTTPS, true",
        "Https, true",
        "' https ', true",
        "'https, http', true",
        "'https,http', true",
        "http, false",
        "'http, https', false",
        "'', false",
        "',https', false",
        "wss, false",
        "on, false",
        "httpss, false",
        "http/https, false",
    })
    void requestCountsAsHttpsWhenTheProxyOfTheClientSaysSo(String protocol, boolean https)
            throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-Proto", protocol);

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().isSecure()).isEqualTo(https);
        assertThat(seenByTheRest().getScheme()).isEqualTo(https ? "https" : "http");
    }

    /** A proxy that sends Postfly plain HTTP outweighs how the request reached Postfly. */
    @Test
    void proxyThatSaysHttpIsBelievedAlsoWhenItReachedPostflyOverHttps() throws Exception {
        request.setRemoteAddr(PROXY);
        request.setSecure(true);
        request.setScheme("https");
        request.addHeader("X-Forwarded-Proto", "http");

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().isSecure()).isFalse();
        assertThat(seenByTheRest().getScheme()).isEqualTo("http");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void proxyThatSaysNothingAboutTheProtocolLeavesItAsItReachedPostfly(boolean https)
            throws Exception {
        request.setRemoteAddr(PROXY);
        request.setSecure(https);
        request.setScheme(https ? "https" : "http");
        request.addHeader("X-Forwarded-For", CLIENT);

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(CLIENT);
        assertThat(seenByTheRest().isSecure()).isEqualTo(https);
        assertThat(seenByTheRest().getScheme()).isEqualTo(https ? "https" : "http");
    }

    @Test
    void proxyThatNamesNoClientIsTakenForTheClient() throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-Proto", "https");

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(PROXY);
        assertThat(seenByTheRest().isSecure()).isTrue();
    }

    @Test
    void clientIsReadFromEveryHeaderWithTheName() throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Forwarded-For", CLIENT + ", 10.0.0.2");

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(CLIENT);
    }

    @Test
    void whatTheClientPutIntoTheHeaderItselfIsNotBelieved() throws Exception {
        request.setRemoteAddr(PROXY);
        request.addHeader("X-Forwarded-For", "10.0.0.7, 198.51.100.7, " + CLIENT);

        filter.doFilter(request, response, rest);

        assertThat(seenByTheRest().getRemoteAddr()).isEqualTo(CLIENT);
    }

    private HttpServletRequest seenByTheRest() {
        assertThat(rest.getRequest()).as("the request went on").isNotNull();
        return (HttpServletRequest) rest.getRequest();
    }
}
