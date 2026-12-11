package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postfly.common.Header;

class WebhookRequestTests {

    private final WebhookRequest request =
            new WebhookRequest(
                    List.of(
                            new Header("X-Event", "push"),
                            new Header("x-trace", "a"),
                            new Header("X-Trace", "b")),
                    new byte[0]);

    @Test
    void findsAHeaderWithoutRegardToCase() {
        assertThat(request.header("x-event")).contains("push");
        assertThat(request.header("X-EVENT")).contains("push");
    }

    @Test
    void headerGivesTheFirstValueOfARepeatedHeader() {
        assertThat(request.header("X-Trace")).contains("a");
    }

    @Test
    void headerValuesGivesEveryValueInOrder() {
        assertThat(request.headerValues("x-TRACE")).containsExactly("a", "b");
    }

    @Test
    void missingHeaderHasNoValue() {
        assertThat(request.header("X-Missing")).isEmpty();
        assertThat(request.headerValues("X-Missing")).isEmpty();
    }

    @Test
    void toStringLeavesOutHeaderValues() {
        assertThat(request.toString()).doesNotContain("push");
    }
}
