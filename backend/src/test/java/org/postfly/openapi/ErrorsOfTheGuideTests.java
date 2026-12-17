package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.postfly.ApiGuide;
import org.postfly.openapi.DocumentCheckConfiguration.Checker;

/** What the check of every answer makes of an error, held against the guide's table of errors. */
class ErrorsOfTheGuideTests {

    private static final Optional<ApiGuide> GUIDE =
            Optional.of(
                    ApiGuide.of(
                            """
                            # The API

                            ## Errors

                            | Status | Code | When |
                            |---|---|---|
                            | `400` | `invalid_input` | A value cannot be used. |
                            | `409` | `slug_taken` | Another source has this slug. |

                            ## Sources
                            """));

    @Test
    void errorThatTheGuideListsWithItsStatusIsFine() {
        assertThat(lacking(400, error("invalid_input"))).isNull();
        assertThat(lacking(409, error("slug_taken"))).isNull();
    }

    @Test
    void errorThatTheGuideDoesNotListIsNamed() {
        assertThat(lacking(409, error("source_in_use")))
                .isEqualTo(
                        "docs/api.md does not list the error source_in_use (409). Add it to the"
                                + " table of errors.");
    }

    @Test
    void errorWithAnotherStatusThanTheGuideHasIsNamed() {
        assertThat(lacking(400, error("slug_taken")))
                .isEqualTo(
                        "docs/api.md lists the error slug_taken with the status 409, and the API"
                                + " answered 400.");
        assertThat(lacking(500, error("invalid_input"))).isNotNull();
    }

    /** An answer that is no error says nothing about the table, whatever it has. */
    @Test
    void answerThatIsNoErrorIsNotLookedAt() {
        assertThat(lacking(200, error("source_in_use"))).isNull();
        assertThat(lacking(399, error("source_in_use"))).isNull();
        assertThat(lacking(204, "")).isNull();
    }

    /** That an error should have the form of the API is for the document check to say. */
    @Test
    void errorWithoutACodeIsLeftToTheDocumentCheck() {
        assertThat(lacking(404, "")).isNull();
        assertThat(lacking(400, "<html>Bad Request</html>")).isNull();
        assertThat(lacking(400, "{\"error\": \"no object\"}")).isNull();
        assertThat(lacking(400, "{\"error\": {\"code\": 5}}")).isNull();
        assertThat(lacking(400, "[1, 2]")).isNull();
    }

    /** A copy of the backend alone has no docs, and its tests run all the same. */
    @Test
    void withoutAGuideNothingIsHeldAgainstIt() {
        assertThat(
                        Checker.errorThatTheGuideLacks(
                                Optional.empty(), 409, bytes(error("source_in_use"))))
                .isNull();
    }

    private static String lacking(int status, String body) {
        return Checker.errorThatTheGuideLacks(GUIDE, status, bytes(body));
    }

    private static String error(String code) {
        return "{\"error\": {\"code\": \"%s\", \"message\": \"No.\", \"details\": {}}}"
                .formatted(code);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
