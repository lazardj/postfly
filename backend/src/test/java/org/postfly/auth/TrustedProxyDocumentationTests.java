package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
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

/**
 * Keeps the part of {@code docs/configuration.md} about reverse proxies honest: what it names and
 * shows must be what the code reads and accepts.
 */
class TrustedProxyDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");
    private static final String HEADING = "## Behind a reverse proxy";
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");
    private static final Pattern EXAMPLE =
            Pattern.compile("^" + TrustedProxies.VARIABLE + "=(.+)$", Pattern.MULTILINE);

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void settingIsInTheTableWithItsDefault() {
        assertThat(guide).contains("\n| `" + TrustedProxies.VARIABLE + "` | empty |");
    }

    @Test
    void everyKindOfEntryInTheGuideIsAccepted() {
        List<String> entries = entriesOfTheTable();

        assertThat(entries).hasSize(3);
        for (String entry : entries) {
            assertThat(TrustedProxies.parse(entry).isEmpty()).as(entry).isFalse();
        }
    }

    /** The example is for a proxy on the same machine, over IPv4 and IPv6. */
    @Test
    void exampleIsAcceptedAndNamesThisMachine() {
        Matcher example = EXAMPLE.matcher(guide);

        assertThat(example.find()).isTrue();
        TrustedProxies proxies = TrustedProxies.parse(example.group(1));
        assertThat(proxies.has("127.0.0.1")).isTrue();
        assertThat(proxies.has("::1")).isTrue();
        assertThat(proxies.has("203.0.113.9")).isFalse();
    }

    @Test
    void messageForAWrongEntryIsTheOneTheCodeGives() {
        InvalidTrustedProxiesException refused =
                catchThrowableOfType(
                        InvalidTrustedProxiesException.class, () -> TrustedProxies.parse("caddy"));

        assertThat(guide).contains("```text\n" + refused.getMessage() + "\n```");
    }

    @Test
    void headersThatTheGuideNamesAreTheOnesTheCodeReads() {
        assertThat(section())
                .contains("**`" + ForwardedRequestFilter.FORWARDED_PROTO + "`.**")
                .contains("**`" + ForwardedRequestFilter.FORWARDED_FOR + "`.**")
                .contains("proxy_set_header " + ForwardedRequestFilter.FORWARDED_FOR + " ")
                .contains("proxy_set_header " + ForwardedRequestFilter.FORWARDED_PROTO + " ");
    }

    private String section() {
        int start = guide.indexOf(HEADING + "\n");
        assertThat(start).as(HEADING).isNotNegative();
        int end = guide.indexOf("\n## ", start + HEADING.length());
        return guide.substring(start, end < 0 ? guide.length() : end);
    }

    /** What is in backticks in the first column of the table of entries. */
    private List<String> entriesOfTheTable() {
        List<String> found = new ArrayList<>();
        for (String line : section().lines().toList()) {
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
