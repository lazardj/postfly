package org.postfly.destinations;

import org.jspecify.annotations.Nullable;

/**
 * What a test request to a destination came to.
 *
 * @param succeeded whether the destination answered with a 2xx status, which is what a delivery
 *     needs to count as delivered
 * @param statusCode the HTTP status of the answer, or {@code null} if there was no answer
 * @param durationMs how long the request took, or {@code null} if it ended before Postfly reached
 *     out to the destination
 * @param responseSnippet the start of the answer's body, or {@code null} if there was none
 * @param error what went wrong when there was no answer, in words for whoever asked for the test,
 *     or {@code null} if there was an answer
 */
public record TestResult(
        boolean succeeded,
        @Nullable Integer statusCode,
        @Nullable Integer durationMs,
        @Nullable String responseSnippet,
        @Nullable String error) {

    /** Without the body of the answer, so that it cannot get into a log by accident. */
    @Override
    public String toString() {
        return "TestResult[succeeded=%s, statusCode=%s, durationMs=%s, snippetChars=%d, error=%s]"
                .formatted(
                        succeeded,
                        statusCode,
                        durationMs,
                        responseSnippet == null ? 0 : responseSnippet.length(),
                        error);
    }
}
