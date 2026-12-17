package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.common.InvalidInputException;
import tools.jackson.databind.json.JsonMapper;

/** Keeps {@code docs/retries.md} honest: what it shows must be what the code does. */
class RetryDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "retries.md");
    private static final Pattern JSON_BLOCK = Pattern.compile("```json\\n(.*?)```", Pattern.DOTALL);

    private String guide;
    private final List<String> examples = new ArrayList<>();

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/retries.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
        Matcher matcher = JSON_BLOCK.matcher(guide);
        while (matcher.find()) {
            examples.add(matcher.group(1));
        }
    }

    @Test
    void everyExampleInTheDocumentationIsAccepted() {
        assertThat(examples).hasSizeGreaterThanOrEqualTo(5);
        for (String example : examples) {
            assertThatCode(() -> RetryPolicy.parse(JsonMapper.shared().readTree(example)))
                    .as(example)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void firstExampleIsThePolicyOfAConnectionThatSetsNone() {
        assertThat(RetryPolicy.parse(JsonMapper.shared().readTree(examples.getFirst())))
                .isEqualTo(RetryPolicy.DEFAULT);
        assertThat(JsonMapper.shared().readTree(examples.getFirst()))
                .as("with every field written out")
                .isEqualTo(RetryPolicy.DEFAULT.toJson());
    }

    @Test
    void messageForAWrongPolicyIsTheOneTheCodeGives() {
        InvalidInputException refused =
                catchThrowableOfType(
                        InvalidInputException.class,
                        () ->
                                RetryPolicy.parse(
                                        JsonMapper.shared().readTree("{\"maxAttempts\": 0}")));

        assertThat(guide).contains("```text\n" + refused.getMessage() + "\n```");
    }

    @Test
    void limitsInTheDocumentationAreTheOnesOfTheCode() {
        assertThat(guide)
                .contains("A whole number from 1 to " + RetryPolicy.MAX_ATTEMPTS_LIMIT + ".")
                .contains("A list of 1 to " + RetryPolicy.MAX_WAITS + " waits.")
                .contains(
                        "from "
                                + RetryPolicy.SHORTEST_WAIT.toSeconds()
                                + " second to "
                                + RetryPolicy.LONGEST_WAIT.toDays()
                                + " days");
    }
}
