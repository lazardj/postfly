package org.postfly.destinations.guard;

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
import org.postfly.destinations.guard.AddressRules.Kind;

/**
 * Keeps the part of {@code docs/configuration.md} about destinations honest: the addresses it lists
 * must be the ones the code blocks, and what it shows must be what the code does.
 */
class GuardDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");
    private static final Pattern EXAMPLE =
            Pattern.compile("^" + Allowlist.VARIABLE + "=(.+)$", Pattern.MULTILINE);

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void addressesThatAreAlwaysBlockedAreTheOnesOfTheCode() {
        assertThat(firstColumnOf("### Addresses that are always blocked"))
                .containsExactlyInAnyOrderElementsOf(AddressRules.blocks(Kind.NEVER));
    }

    @Test
    void privateAddressesAreTheOnesOfTheCode() {
        assertThat(firstColumnOf("### Private addresses"))
                .containsExactlyInAnyOrderElementsOf(AddressRules.blocks(Kind.PRIVATE));
    }

    @Test
    void everyKindOfAllowlistEntryInTheDocumentationIsAccepted() {
        List<String> entries = firstColumnOf("### Allowlist");

        assertThat(entries).hasSize(4);
        for (String entry : entries) {
            assertThatCode(() -> Allowlist.parse(entry)).as(entry).doesNotThrowAnyException();
            assertThat(Allowlist.parse(entry).isEmpty()).as(entry).isFalse();
        }
    }

    @Test
    void allowlistExampleIsAccepted() {
        Matcher example = EXAMPLE.matcher(guide);

        assertThat(example.find()).isTrue();
        assertThat(Allowlist.parse(example.group(1)).isEmpty()).isFalse();
        assertThat(example.group(1).split(",")).hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    void messageForAWrongEntryIsTheOneTheCodeGives() {
        InvalidAllowlistException refused =
                catchThrowableOfType(
                        InvalidAllowlistException.class,
                        () -> Allowlist.parse("https://hooks.example.com"));

        assertThat(guide).contains("```text\n" + refused.getMessage() + "\n```");
    }

    @Test
    void settingsAreListedWithTheirDefaults() {
        assertThat(guide)
                .contains("| `" + DestinationGuard.ALLOW_PRIVATE_VARIABLE + "` | `true` |")
                .contains("| `" + Allowlist.VARIABLE + "` | empty |");
    }

    /** What is in backticks in the first column of the table under a heading. */
    private List<String> firstColumnOf(String heading) {
        int start = guide.indexOf(heading + "\n");
        assertThat(start).as(heading).isNotNegative();
        int end = guide.indexOf("\n#", start + heading.length());
        String section = guide.substring(start, end < 0 ? guide.length() : end);
        List<String> found = new ArrayList<>();
        for (String line : section.lines().toList()) {
            if (!line.startsWith("| `")) {
                continue;
            }
            Matcher inBackticks = IN_BACKTICKS.matcher(line.substring(1, line.indexOf('|', 1)));
            while (inBackticks.find()) {
                found.add(inBackticks.group(1));
            }
        }
        return found;
    }
}
