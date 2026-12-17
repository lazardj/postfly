package org.postfly.openapi;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.postfly.ApiGuide;
import org.springdoc.webmvc.api.OpenApiWebMvcResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Makes every test of the API a test of the OpenAPI document as well: each request that a test
 * sends through {@code MockMvc}, and its answer, is held against the document ({@link
 * DocumentCheck}). A test whose request the document is wrong about fails, and says where the two
 * do not agree.
 *
 * <p>So the document is checked with every value that some test gets out of the API, such as a
 * field that is {@code null} for once, and not only with the few that a test of the document itself
 * would think of.
 *
 * <p>The guide to the API ({@code docs/api.md}) is held to the API in the same way, for its table
 * of errors: an error that a test gets and the table does not list fails that test ({@link
 * ApiGuide#problemWith}).
 */
@TestConfiguration(proxyBeanMethods = false)
public class DocumentCheckConfiguration {

    @Bean
    Checker documentChecker(ObjectProvider<OpenApiWebMvcResource> springdoc) {
        return new Checker(springdoc);
    }

    @Bean
    MockMvcBuilderCustomizer holdEveryAnswerAgainstTheDocument(Checker checker) {
        return builder -> builder.alwaysDo(checker::check);
    }

    /** Holds exchanges against the document, which it asks springdoc for once. */
    public static final class Checker {

        private final ObjectProvider<OpenApiWebMvcResource> springdoc;
        private final AtomicLong checked = new AtomicLong();
        private Optional<ApiGuide> guide = ApiGuide.read();
        private DocumentCheck check;

        Checker(ObjectProvider<OpenApiWebMvcResource> springdoc) {
            this.springdoc = springdoc;
        }

        /** How many requests to the API were held against the document so far. */
        public long checked() {
            return checked.get();
        }

        /**
         * Holds the errors against another guide from now on. For the test of this check, which
         * puts the guide back that it gets.
         *
         * @return the guide that the errors were held against so far
         */
        Optional<ApiGuide> holdErrorsAgainst(Optional<ApiGuide> other) {
            Optional<ApiGuide> before = guide;
            guide = other;
            return before;
        }

        void check(MvcResult result) {
            MockHttpServletRequest request = result.getRequest();
            if (!request.getRequestURI().startsWith("/api/")) {
                return;
            }
            List<String> problems = documentCheck().problems(exchangeOf(result));
            checked.incrementAndGet();
            if (!problems.isEmpty()) {
                // An error and no exception: MockMvcTester keeps an exception for the test to
                // look at, and the test would go on.
                throw new AssertionError(
                        "The API and its OpenAPI document do not agree. If the API is right, say"
                                + " so where the document is written: in the controller, or in the"
                                + " schemas of the feature.\n"
                                + String.join("\n", problems));
            }
            MockHttpServletResponse response = result.getResponse();
            String unlisted =
                    errorThatTheGuideLacks(
                            guide, response.getStatus(), response.getContentAsByteArray());
            if (unlisted != null) {
                throw new AssertionError(
                        "%s %s was answered with an error that the guide to the API lacks. %s"
                                .formatted(request.getMethod(), request.getRequestURI(), unlisted));
            }
        }

        /**
         * What the guide lacks for an answer of the API, or {@code null}: the answer is no error,
         * or the guide lists its code with its status.
         *
         * @param guide the guide, or empty where the tests run without the docs
         * @param body the body of the answer
         */
        static String errorThatTheGuideLacks(Optional<ApiGuide> guide, int status, byte[] body) {
            if (guide.isEmpty() || status < 400) {
                return null;
            }
            String code;
            try {
                code =
                        JsonMapper.shared()
                                .readTree(body)
                                .path("error")
                                .path("code")
                                .stringValue(null);
            } catch (RuntimeException e) {
                // No JSON. That it should be is for the document check to say.
                return null;
            }
            return code == null ? null : guide.get().problemWith(status, code);
        }

        private synchronized DocumentCheck documentCheck() {
            if (check == null) {
                HttpServletRequest asker = new MockHttpServletRequest("GET", "/api/openapi.json");
                JsonNode document =
                        JsonMapper.builder()
                                .build()
                                .readTree(
                                        springdoc
                                                .getObject()
                                                .openapiJson(
                                                        asker, "/api/openapi.json", Locale.ROOT));
                check = new DocumentCheck(document);
            }
            return check;
        }

        private static DocumentCheck.Exchange exchangeOf(MvcResult result) {
            MockHttpServletRequest request = result.getRequest();
            MockHttpServletResponse response = result.getResponse();
            Map<String, String> query = new LinkedHashMap<>();
            request.getParameterMap()
                    .forEach(
                            (name, values) -> query.put(name, values.length == 0 ? "" : values[0]));
            byte[] sent = request.getContentAsByteArray();
            return new DocumentCheck.Exchange(
                    request.getMethod(),
                    request.getRequestURI(),
                    (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                    query,
                    sent == null ? "" : new String(sent, StandardCharsets.UTF_8),
                    response.getStatus(),
                    response.getContentType(),
                    new String(response.getContentAsByteArray(), StandardCharsets.UTF_8));
        }
    }
}
