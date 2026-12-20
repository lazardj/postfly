package org.postfly.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

/** Which id of the URL of a request of the API goes into the log context. */
class LogContextInterceptorTests {

    private static final String ID = "0193f2a8-7c1e-7b4d-9a6f-3e2d1c0b9a87";

    @AfterEach
    void cleanUp() {
        MDC.clear();
    }

    @ParameterizedTest
    @CsvSource({
        "/api/sources/{id}, sourceId",
        "/api/sources/{id}/rotate-secret, sourceId",
        "/api/events/{id}, eventId",
        "/api/events/{id}/replay, eventId",
        "/api/deliveries/{id}/retry, deliveryId",
        "/api/destinations/{id}, destinationId",
        "/api/destinations/{id}/test, destinationId"
    })
    void idOfTheUrlIsPut(String pattern, String field) {
        handle(pattern, Map.of("id", ID));

        assertThat(MDC.getCopyOfContextMap()).isEqualTo(Map.of(field, ID));
    }

    /** As the handler reads it: in the form of a UUID. */
    @Test
    void idIsPutAsAUuid() {
        handle("/api/events/{id}", Map.of("id", ID.toUpperCase()));

        assertThat(MDC.get(LogContext.EVENT_ID)).isEqualTo(ID);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/connections/{id}",
                "/api/api-keys/{id}",
                "/api/sources/{source}/{id}",
                "/api/stats",
                "/api/stats/activity"
            })
    void otherUrlsPutNothing(String pattern) {
        handle(pattern, Map.of("id", ID));

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "", "../events", "0193f2a8-7c1e-7b4d-9a6f"})
    void idThatIsNoUuidIsNotPut(String id) {
        handle("/api/sources/{id}", Map.of("id", id));

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void requestWithoutAPatternPutsNothing() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("id", ID));

        assertThat(
                        new LogContextInterceptor()
                                .preHandle(request, new MockHttpServletResponse(), new Object()))
                .isTrue();
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void requestGoesOnInAnyCase() {
        assertThat(handle("/api/sources/{id}", Map.of("id", "orders"))).isTrue();
        assertThat(handle("/api/sources/{id}", Map.of("id", UUID.randomUUID().toString())))
                .isTrue();
    }

    private static boolean handle(String pattern, Map<String, String> variables) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, variables);
        return new LogContextInterceptor()
                .preHandle(request, new MockHttpServletResponse(), new Object());
    }
}
