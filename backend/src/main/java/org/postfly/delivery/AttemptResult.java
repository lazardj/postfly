package org.postfly.delivery;

import java.util.List;
import org.postfly.common.Header;

/** What one attempt to send a delivery came to. */
public sealed interface AttemptResult {

    /**
     * The destination answered.
     *
     * @param status the HTTP status of the answer
     * @param headers the headers of the answer
     * @param bodySnippet the start of the answer's body, or {@code null} if it had none
     * @param durationMs how long the attempt took
     */
    record Response(int status, List<Header> headers, String bodySnippet, int durationMs)
            implements AttemptResult {

        public Response {
            headers = List.copyOf(headers);
        }
    }

    /**
     * There was no answer.
     *
     * @param error what went wrong, in words for the people who look at the delivery: a timeout, a
     *     refused connection, an address that Postfly does not send to
     * @param retryable whether trying again can help. A timeout can pass. A blocked address stays
     *     blocked.
     * @param durationMs how long the attempt took, or {@code null} if no request was sent
     */
    record Failure(String error, boolean retryable, Integer durationMs) implements AttemptResult {}
}
