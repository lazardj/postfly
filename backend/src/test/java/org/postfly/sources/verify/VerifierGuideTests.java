package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.ApiGuide;
import org.postfly.common.Header;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Keeps what {@code docs/api.md} says about the verifiers honest: their options, what an option is
 * by itself, and the headers that they read.
 */
class VerifierGuideTests {

    private static final String OPTIONS = "### The options of the hmac verifier";
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");
    private static final byte[] SECRET = "a secret of the tests".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY = "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8);

    private final HmacVerifier hmac = new HmacVerifier();

    private ApiGuide guide;

    @BeforeEach
    void readTheGuide() {
        assumeTrue(ApiGuide.read().isPresent(), "docs/api.md is not next to the backend folder");
        guide = ApiGuide.read().orElseThrow();
    }

    @Test
    void optionsOfHmacAreTheOnesOfTheGuide() {
        ObjectNode all = JsonMapper.shared().createObjectNode();
        guide.table(OPTIONS).keySet().forEach(option -> all.put(option, exampleOf(option)));

        assertThat(all.propertyNames())
                .containsExactlyInAnyOrder("header", "algorithm", "encoding", "prefix");
        assertThatCode(() -> hmac.checkConfig(all)).doesNotThrowAnyException();
        ObjectNode withOneMore = all.deepCopy().put("digest", "sha256");
        assertThatThrownBy(() -> hmac.checkConfig(withOneMore))
                .isInstanceOf(InvalidVerifierConfigException.class);
    }

    @Test
    void choicesOfHmacAreTheOnesOfTheGuide() {
        Map<String, String> meanings = guide.meanings(OPTIONS);

        for (String option : List.of("algorithm", "encoding")) {
            List<String> choices = inBackticks(meanings.get(option));
            assertThat(choices).as(option).hasSizeGreaterThan(1);
            for (String choice : choices) {
                ObjectNode config = config().put(option, choice);
                assertThatCode(() -> hmac.checkConfig(config))
                        .as("%s %s", option, choice)
                        .doesNotThrowAnyException();
            }
            ObjectNode other = config().put(option, "another");
            assertThatThrownBy(() -> hmac.checkConfig(other))
                    .as("the message names every choice of %s", option)
                    .hasMessageContaining(String.join(", ", choices));
        }
    }

    /** With the header alone, the signature is what the guide says it is by itself. */
    @Test
    void hmacGoesByWhatTheGuideSaysAnOptionIsByItself() throws Exception {
        Map<String, String> byItself = guide.table(OPTIONS);
        assertThat(byItself)
                .containsEntry("header", "none, required")
                .containsEntry("algorithm", "`sha256`")
                .containsEntry("encoding", "`hex`")
                .containsEntry("prefix", "none");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal(BODY));
        WebhookRequest request =
                new WebhookRequest(List.of(new Header("X-Signature", signature)), BODY);

        assertThat(hmac.verify(request, SECRET, config()).isVerified()).isTrue();
        assertThatThrownBy(() -> hmac.checkConfig(JsonMapper.shared().createObjectNode()))
                .as("the header is required")
                .isInstanceOf(InvalidVerifierConfigException.class);
    }

    @Test
    void toleranceOfStripeIsWhatTheGuideSaysItIsByItself() {
        assertThat(guide.meanings("### Verifiers").get("stripe"))
                .startsWith("`toleranceSeconds`:")
                .endsWith("`%d` by itself.".formatted(StripeVerifier.DEFAULT_TOLERANCE_SECONDS));
    }

    @Test
    void headersOfGitHubAndStripeAreTheOnesThatTheVerifiersRead() {
        Map<String, String> checks = guide.table("### Verifiers");

        assertThat(inBackticks(checks.get("github")))
                .containsExactly(GitHubVerifier.SIGNATURE_HEADER);
        assertThat(inBackticks(checks.get("stripe")))
                .containsExactly(StripeVerifier.SIGNATURE_HEADER);
        assertThat(guide.table("### Dedupe modes").get("provider_id"))
                .contains("the header `%s` for `github`".formatted(GitHubVerifier.DELIVERY_HEADER));
    }

    private static ObjectNode config() {
        return JsonMapper.shared().createObjectNode().put("header", "X-Signature");
    }

    /** A value of an option that can be used: the example of the guide, or its first choice. */
    private String exampleOf(String option) {
        List<String> named = inBackticks(guide.meanings(OPTIONS).get(option));
        assertThat(named).as("the guide has a value for %s", option).isNotEmpty();
        return named.get(0);
    }

    private static List<String> inBackticks(String text) {
        List<String> found = new ArrayList<>();
        Matcher inBackticks = IN_BACKTICKS.matcher(text);
        while (inBackticks.find()) {
            found.add(inBackticks.group(1));
        }
        return found;
    }
}
