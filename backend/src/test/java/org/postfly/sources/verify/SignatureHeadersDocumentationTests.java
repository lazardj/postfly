package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps what {@code docs/configuration.md} says about the header of a signature honest: the headers
 * that it names for a kind of source must be the ones that the verifier of that kind names.
 */
class SignatureHeadersDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");
    private static final String START =
            "- The header in which a source checks its signature needs no entry.";
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");

    private String point;

    @BeforeEach
    void readThePointOfTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        String guide = Files.readString(GUIDE);
        int start = guide.indexOf(START);
        assertThat(start).as(START).isNotNegative();
        point = guide.substring(start, guide.indexOf("\n- ", start + START.length()));
    }

    @Test
    void headersOfAGitHubSourceAreTheOnesThatItsVerifierNames() {
        assertThat(namedBefore("for a `github` source"))
                .containsExactlyInAnyOrderElementsOf(new GitHubVerifier().signatureHeaders(null));
    }

    @Test
    void headerOfAStripeSourceIsTheOneThatItsVerifierNames() {
        StripeVerifier stripe = new StripeVerifier(Clock.systemUTC());

        assertThat(namedBefore("for a `stripe` source"))
                .containsExactlyInAnyOrderElementsOf(stripe.signatureHeaders(null));
    }

    @Test
    void headerOfAnHmacSourceIsTheOneOfItsOptions() {
        assertThat(point).contains("the header that its options name, such as `X-My-Signature`");
        assertThat(
                        new HmacVerifier()
                                .signatureHeaders(
                                        JsonMapper.shared()
                                                .readTree("{\"header\": \"X-My-Signature\"}")))
                .containsExactly("X-My-Signature");
    }

    /**
     * The headers in backticks between the kind of source before this one, or the colon, and the
     * words that name this kind.
     */
    private List<String> namedBefore(String words) {
        int end = point.indexOf(words);
        assertThat(end).as(words).isNotNegative();
        int start = Math.max(point.lastIndexOf(" source", end - 1), point.indexOf(": "));
        List<String> names = new ArrayList<>();
        Matcher inBackticks = IN_BACKTICKS.matcher(point.substring(start, end));
        while (inBackticks.find()) {
            names.add(inBackticks.group(1));
        }
        return names;
    }
}
