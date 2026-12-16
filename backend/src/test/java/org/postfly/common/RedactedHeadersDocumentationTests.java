package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Keeps the part of {@code docs/configuration.md} about the headers that are not shown honest: the
 * headers it lists must be the ones that Postfly hides by itself, and what it shows must be what
 * the code reads and says.
 */
class RedactedHeadersDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");
    private static final String HEADING = "## Headers that are not shown";
    private static final Pattern EXAMPLE =
            Pattern.compile("^" + RedactedHeaders.VARIABLE + "=(.+)$", Pattern.MULTILINE);

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void settingIsInTheTableOfSettings() {
        assertThat(guide).contains("\n| `" + RedactedHeaders.VARIABLE + "` | see below |");
    }

    @Test
    void headersInTheGuideAreTheOnesThatPostflyHidesByItself() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        RedactedHeaders byItself =
                RedactedHeaders.parse(environment.getProperty("postfly.redacted-headers"));

        List<String> listed = headersOfTheTable();

        assertThat(listed).hasSize(8).doesNotHaveDuplicates();
        assertThat(listed.stream().map(name -> name.toLowerCase(Locale.ROOT)).sorted().toList())
                .isEqualTo(byItself.names());
    }

    @Test
    void exampleIsAcceptedAndReplacesTheList() {
        Matcher example = EXAMPLE.matcher(section());

        assertThat(example.find()).isTrue();
        RedactedHeaders redacted = RedactedHeaders.parse(example.group(1));
        assertThat(redacted.names()).containsExactly("authorization", "cookie", "x-my-signature");
        assertThat(redacted.has("Stripe-Signature"))
                .as("what the guide says about the example")
                .isFalse();
        assertThat(section()).contains("the value of\n  `Stripe-Signature` is shown");
    }

    @Test
    void settingOfNothingIsWrittenAsTheGuideShowsIt() {
        assertThat(section()).contains("(`" + RedactedHeaders.VARIABLE + "=`)");
        assertThat(RedactedHeaders.parse("").isEmpty()).isTrue();
    }

    @Test
    void messageForAWrongEntryIsTheOneTheCodeGives() {
        InvalidRedactedHeadersException refused =
                catchThrowableOfType(
                        InvalidRedactedHeadersException.class,
                        () -> RedactedHeaders.parse("Auth orization"));

        assertThat(section()).contains("```text\n" + refused.getMessage() + "\n```");
    }

    private String section() {
        int start = guide.indexOf(HEADING + "\n");
        assertThat(start).as(HEADING).isNotNegative();
        int end = guide.indexOf("\n## ", start + HEADING.length());
        return guide.substring(start, end < 0 ? guide.length() : end);
    }

    /** What is in backticks in the first column of the table of headers. */
    private List<String> headersOfTheTable() {
        List<String> found = new ArrayList<>();
        for (String line : section().lines().toList()) {
            if (line.startsWith("| `")) {
                found.add(line.substring(3, line.indexOf('`', 3)));
            }
        }
        return found;
    }
}
