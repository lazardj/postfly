package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class ApiQueryFilterTests {

    private static final String UNREADABLE =
            "{\"error\":{\"code\":\"invalid_input\",\"message\":\"The query string of the request"
                    + " cannot be read. Write its names and values as UTF-8, with a % and two hex"
                    + " digits for a byte that a URL cannot have.\",\"details\":{}}}";

    private final ApiQueryFilter filter =
            new ApiQueryFilter(
                    new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())));

    // The parameters behind the filter

    @Test
    void parametersBehindTheFilterAreThoseOfTheQueryString() throws Exception {
        HttpServletRequest behind = behind(get("source=a&limit=5&limit=6&q=a+b%21"));

        assertThat(behind.getParameter("source")).isEqualTo("a");
        assertThat(behind.getParameter("limit")).as("the first of them").isEqualTo("5");
        assertThat(behind.getParameter("q")).isEqualTo("a b!");
        assertThat(behind.getParameter("other")).isNull();
        assertThat(behind.getParameterValues("limit")).containsExactly("5", "6");
        assertThat(behind.getParameterValues("other")).isNull();
        assertThat(Collections.list(behind.getParameterNames()))
                .containsExactly("source", "limit", "q");
        assertThat(behind.getParameterMap().keySet()).containsExactly("source", "limit", "q");
        assertThat(behind.getParameterMap().get("limit")).containsExactly("5", "6");
    }

    @Test
    void requestWithoutAQueryStringHasNoParameters() throws Exception {
        HttpServletRequest behind = behind(get(null));

        assertThat(behind.getParameterMap()).isEmpty();
        assertThat(behind.getParameterNames().hasMoreElements()).isFalse();
        assertThat(behind.getParameter("q")).isNull();
        assertThat(behind.getParameterValues("q")).isNull();
    }

    /** The rest of the request is the request that came. */
    @Test
    void queryStringAndEverythingElseStayAsTheyCame() throws Exception {
        MockHttpServletRequest request = get("q=a+b%21");
        request.addHeader("Authorization", "Bearer pf_abc");
        request.setContent("{}".getBytes());

        HttpServletRequest behind = behind(request);

        assertThat(behind.getQueryString()).isEqualTo("q=a+b%21");
        assertThat(behind.getRequestURI()).isEqualTo("/api/events");
        assertThat(behind.getHeader("Authorization")).isEqualTo("Bearer pf_abc");
        assertThat(behind.getInputStream().readAllBytes()).isEqualTo("{}".getBytes());
    }

    @Test
    void parametersCannotBeChangedByWhatReadsThem() throws Exception {
        Map<String, String[]> parameters = behind(get("q=a")).getParameterMap();

        assertThatThrownBy(() -> parameters.put("limit", new String[] {"1"}))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> parameters.remove("q"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // The server is not asked

    /**
     * The server reads the parameters when it is asked for one, and it fails then on a query string
     * that it cannot read and on more parameters than it counts.
     */
    @Test
    void serverIsNeverAskedForAParameter() throws Exception {
        HttpServletRequest behind = behind(new FailsWhenAsked("q=a&limit=5"));

        assertThat(behind.getParameter("q")).isEqualTo("a");
        assertThat(behind.getParameterValues("limit")).containsExactly("5");
        assertThat(Collections.list(behind.getParameterNames())).containsExactly("q", "limit");
        assertThat(behind.getParameterMap()).containsOnlyKeys("q", "limit");
    }

    /** The server reads the body of a form as parameters. The API reads no form. */
    @Test
    void fieldsOfAFormInTheBodyAreNoParameters() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setQueryString("q=a");
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent("email=a%40b.test&_csrf=token".getBytes());
        // What the server makes of such a body.
        request.setParameter("q", "a");
        request.setParameter("email", "a@b.test");
        request.setParameter("_csrf", "token");

        HttpServletRequest behind = behind(request);

        assertThat(behind.getParameterMap()).containsOnlyKeys("q");
        assertThat(behind.getParameter("email")).isNull();
        assertThat(behind.getParameter("_csrf")).isNull();
        assertThat(behind.getParameterValues("email")).isNull();
        assertThat(Collections.list(behind.getParameterNames())).containsExactly("q");
        assertThat(behind.getInputStream().readAllBytes())
                .as("the body is there to be read, and refused, as what it is")
                .isEqualTo("email=a%40b.test&_csrf=token".getBytes());
    }

    // A query string that cannot be read

    @ParameterizedTest
    @ValueSource(strings = {"q=%zz", "q=%", "=5", "q=%ff", "limit=5&q=%c3%28", "%zz"})
    void queryStringThatCannotBeReadIsAnsweredWith400AndGoesNoFurther(String query)
            throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new FailsWhenAsked(query), response, chain);

        assertThat(chain.getRequest()).as("nothing behind the filter is reached").isNull();
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(response.getContentAsString()).isEqualTo(UNREADABLE);
    }

    @Test
    void answerRepeatsNothingOfTheQueryString() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(get("q=sk_live_secret%zz"), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).doesNotContain("sk_live").doesNotContain("%zz");
    }

    private HttpServletRequest behind(MockHttpServletRequest request) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).as("the request went on").isNotNull();
        return (HttpServletRequest) chain.getRequest();
    }

    private static MockHttpServletRequest get(String query) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/events");
        request.setQueryString(query);
        return request;
    }

    /** A request that fails as the server does when it cannot read the parameters. */
    private static final class FailsWhenAsked extends MockHttpServletRequest {

        FailsWhenAsked(String query) {
            super("GET", "/api/events");
            setQueryString(query);
        }

        @Override
        public String getParameter(String name) {
            throw asked();
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            throw asked();
        }

        @Override
        public Enumeration<String> getParameterNames() {
            throw asked();
        }

        @Override
        public String[] getParameterValues(String name) {
            throw asked();
        }

        private static IllegalStateException asked() {
            return new IllegalStateException("The server was asked for the parameters.");
        }
    }
}
