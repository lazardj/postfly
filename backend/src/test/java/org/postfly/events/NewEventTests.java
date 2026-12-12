package org.postfly.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.common.Header;

class NewEventTests {

    @Test
    void toStringLeavesOutHeadersQueryAndBody() {
        NewEvent event =
                new NewEvent(
                        UUID.randomUUID(),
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
}
