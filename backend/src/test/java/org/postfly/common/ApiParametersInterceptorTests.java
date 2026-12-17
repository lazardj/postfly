package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

class ApiParametersInterceptorTests {

    private static final String NO_PARAMETERS = "This URL takes no parameters.";

    private final ApiParametersInterceptor interceptor = new ApiParametersInterceptor();

    /** Handlers as the controllers have them, for what they declare. */
    @SuppressWarnings("unused")
    static class Handlers {

        void none() {}

        @Parameter(name = "source", in = ParameterIn.QUERY)
        @Parameter(name = "limit", in = ParameterIn.QUERY)
        @Parameter(name = "q", in = ParameterIn.QUERY)
        void some() {}

        @Parameter(name = "q", in = ParameterIn.QUERY)
        void one() {}

        @Parameter(name = "id", in = ParameterIn.PATH)
        @Parameter(name = "X-Trace", in = ParameterIn.HEADER)
        @Parameter(name = "sid", in = ParameterIn.COOKIE)
        @Parameter(name = "unsaid")
        void elsewhere() {}

        void withAHiddenBody(@Parameter(hidden = true) String body) {}
    }

    // A handler that declares no query parameter

    @ParameterizedTest
    @ValueSource(strings = {"none", "elsewhere", "withAHiddenBody"})
    void requestWithoutParametersGoesOn(String handler) {
        assertThat(goesOn(handler)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "none, x",
        "none, source",
        "none, q",
        "none, connectionIds",
        // Declared, but for another place than the query string
        "elsewhere, id",
        "elsewhere, X-Trace",
        "elsewhere, sid",
        // Without its place, it is not said to be in the query string
        "elsewhere, unsaid",
        // On a parameter of the method, and not on the method
        "withAHiddenBody, body",
    })
    void anyParameterIsRefusedByItsName(String handler, String name) {
        InvalidInputException refused = refused(handler, name, "1");

        assertThat(refused.field()).isEqualTo(name);
        assertThat(refused).hasMessage(NO_PARAMETERS);
    }

    @Test
    void parameterIsRefusedWhateverItsValueIs() {
        assertThat(refused("none", "x", "")).hasMessage(NO_PARAMETERS);
        assertThat(refused("none", "x", "true", "x", "false")).hasMessage(NO_PARAMETERS);
    }

    /** The same request gets the same answer: the first name by the alphabet. */
    @Test
    void firstOfSeveralParametersByTheAlphabetIsTheOneThatIsNamed() {
        assertThat(refused("none", "limit", "5", "cursor", "abc", "state", "FAILED").field())
                .isEqualTo("cursor");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<script>", "a b", "näme", "a\nb", "x[]"})
    void nameThatIsNotPlainIsNotRepeated(String name) {
        InvalidInputException refused = refused("none", name, "1");

        assertThat(refused.field()).isNull();
        assertThat(refused).hasMessage(NO_PARAMETERS);
    }

    // A handler that declares some

    @Test
    void parametersThatTheHandlerDeclaresGoOn() {
        assertThat(goesOn("some")).isTrue();
        assertThat(goesOn("some", "source", "a")).isTrue();
        assertThat(goesOn("some", "q", "paid", "limit", "5", "source", "a")).isTrue();
        assertThat(goesOn("one", "q", "paid")).isTrue();
    }

    /** What a value is for is the handler's to say, so no value is held against anything here. */
    @Test
    void valueThatTheHandlerWillRefuseGoesOn() {
        assertThat(goesOn("some", "limit", "not a number")).isTrue();
        assertThat(goesOn("some", "q", "")).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"some, sources", "some, Source", "some, page", "one, source", "one, limit"})
    void parameterThatTheHandlerDoesNotDeclareIsRefusedWithTheOnesThatItDoes(
            String handler, String name) {
        InvalidInputException refused = refused(handler, "q", "paid", name, "1");

        assertThat(refused.field()).isEqualTo(name);
        assertThat(refused)
                .hasMessage(
                        "The request has a parameter that this URL does not take. It takes: "
                                + (handler.equals("some") ? "limit, q, source." : "q."));
    }

    @Test
    void parameterThatIsThereTwiceIsRefused() {
        InvalidInputException refused = refused("some", "limit", "1", "limit", "2");

        assertThat(refused.field()).isEqualTo("limit");
        assertThat(refused).hasMessage("The request can have limit once.");
    }

    /** One interceptor stands in front of every handler. */
    @Test
    void whatOneHandlerDeclaresDoesNotCountForAnother() {
        assertThat(goesOn("some", "source", "a")).isTrue();
        assertThat(refused("none", "source", "a")).hasMessage(NO_PARAMETERS);
        assertThat(refused("one", "source", "a")).hasMessageEndingWith("It takes: q.");
        assertThat(goesOn("some", "source", "a", "limit", "5")).isTrue();
        assertThat(refused("none", "q", "a")).hasMessage(NO_PARAMETERS);
        assertThat(goesOn("one", "q", "a")).isTrue();
    }

    // What is no method of a controller

    /** A file of the web UI, or the answer that there is nothing: neither reads a parameter. */
    @Test
    void handlerThatIsNoMethodIsLeftAlone() {
        MockHttpServletRequest request = request("x", "1");

        assertThat(
                        interceptor.preHandle(
                                request,
                                new MockHttpServletResponse(),
                                new ResourceHttpRequestHandler()))
                .isTrue();
    }

    @Test
    void namesAreReadFromTheMethodAndOnlyThoseOfTheQueryString() throws Exception {
        assertThat(ApiParametersInterceptor.declaredBy(Handlers.class.getDeclaredMethod("some")))
                .containsExactly("limit", "q", "source");
        assertThat(ApiParametersInterceptor.declaredBy(Handlers.class.getDeclaredMethod("none")))
                .isEmpty();
        assertThat(
                        ApiParametersInterceptor.declaredBy(
                                Handlers.class.getDeclaredMethod("elsewhere")))
                .isEmpty();
        assertThat(
                        ApiParametersInterceptor.declaredBy(
                                Handlers.class.getDeclaredMethod("withAHiddenBody", String.class)))
                .isEmpty();
    }

    private boolean goesOn(String handler, String... namesAndValues) {
        return interceptor.preHandle(
                request(namesAndValues), new MockHttpServletResponse(), handler(handler));
    }

    private InvalidInputException refused(String handler, String... namesAndValues) {
        MockHttpServletRequest request = request(namesAndValues);
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () ->
                                interceptor.preHandle(
                                        request, new MockHttpServletResponse(), handler(handler)));
        assertThat(refused).as("the request is refused").isNotNull();
        return refused;
    }

    private static HandlerMethod handler(String name) {
        for (var method : Handlers.class.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                return new HandlerMethod(new Handlers(), method);
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static MockHttpServletRequest request(String... namesAndValues) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/things");
        for (int i = 0; i < namesAndValues.length; i += 2) {
            request.addParameter(namesAndValues[i], namesAndValues[i + 1]);
        }
        return request;
    }
}
