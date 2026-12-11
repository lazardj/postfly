package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.common.Header;

class EventTests {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID SOURCE_ID = UUID.randomUUID();
    private static final Instant RECEIVED_AT = Instant.parse("2026-01-02T03:04:05Z");

    @Test
    void eventsWithTheSameBodyBytesAreEqual() {
        assertThat(event("{\"a\": 1}"))
                .isEqualTo(event("{\"a\": 1}"))
                .hasSameHashCodeAs(event("{\"a\": 1}"))
                .isNotEqualTo(event("{\"a\": 2}"));
    }

    @Test
    void toStringLeavesOutHeadersQueryAndBody() {
        assertThat(event("{\"card\": \"4242\"}").toString())
                .contains(ID.toString(), "POST", "/in/orders", "bodyBytes=16")
                .doesNotContain("4242", "tok_s3cret", "Authorization", "token=abc");
    }

    @Test
    void newEventToStringLeavesOutHeadersQueryAndBody() {
        NewEvent event =
                new NewEvent(
                        SOURCE_ID,
                        "evt_1",
                        "POST",
                        "/in/orders",
                        "token=abc",
                        List.of(new Header("Authorization", "Bearer tok_s3cret")),
                        "{\"card\": \"4242\"}".getBytes(StandardCharsets.UTF_8),
                        "application/json",
                        true);

        assertThat(event.toString())
                .contains("POST", "/in/orders", "bodyBytes=16")
                .doesNotContain("4242", "tok_s3cret", "Authorization", "token=abc");
    }

    private static Event event(String body) {
        return new Event(
                ID,
                SOURCE_ID,
                "evt_1",
                "POST",
                "/in/orders",
                "token=abc",
                List.of(new Header("Authorization", "Bearer tok_s3cret")),
                body.getBytes(StandardCharsets.UTF_8),
                "application/json",
                true,
                RECEIVED_AT);
    }
}
