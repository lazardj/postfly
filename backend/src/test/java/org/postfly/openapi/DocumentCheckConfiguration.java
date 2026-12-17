package org.postfly.openapi;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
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
        private DocumentCheck check;

        Checker(ObjectProvider<OpenApiWebMvcResource> springdoc) {
            this.springdoc = springdoc;
        }

        /** How many requests to the API were held against the document so far. */
        public long checked() {
            return checked.get();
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
