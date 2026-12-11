package org.postfly.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postfly.common.Header;

class ReceivedRequestTests {

    @Test
    void toStringLeavesOutHeadersQueryAndBody() {
        ReceivedRequest request =
                new ReceivedRequest(
                        "POST",
                        "/in/orders",
                        "token=abc",
                        List.of(new Header("Authorization", "Bearer tok_s3cret")),
                        "{\"card\": \"4242\"}".getBytes(StandardCharsets.UTF_8),
                        "application/json");

        assertThat(request.toString())
                .contains("POST", "/in/orders", "bodyBytes=16")
                .doesNotContain("4242", "tok_s3cret", "Authorization", "token=abc");
    }
}
