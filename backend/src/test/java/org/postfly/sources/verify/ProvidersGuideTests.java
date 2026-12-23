package org.postfly.sources.verify;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.ApiGuide;
import org.postfly.common.Header;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps what {@code docs/providers.md} says honest: the headers that the verifiers read, how a
 * signature of GitHub and of Stripe is made, how far the time of a Stripe webhook may be off, and
 * what the {@code hmac} verifier can be told.
 */
class ProvidersGuideTests {

    private static final Path GUIDE = Path.of("..", "docs", "providers.md");
    private static final byte[] BODY = "{\"id\": \"evt_guide\"}".getBytes(UTF_8);
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final String HMAC_SECTION = "Another sender that signs with an HMAC";

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        assumeTrue(Files.exists(GUIDE), "docs/providers.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void tableNamesTheHeadersThatTheVerifiersRead() {
        assertThat(guide)
                .contains(
                        "| [GitHub](#github) | **GitHub** | `%s` | The header `%s` |"
                                .formatted(
                                        GitHubVerifier.SIGNATURE_HEADER,
                                        GitHubVerifier.DELIVERY_HEADER))
                .contains(
                        "| [Stripe](#stripe) | **Stripe** | `%s` | The `id` of the event"
                                .formatted(StripeVerifier.SIGNATURE_HEADER));
    }

    @Test
    void gitHubIsCheckedAsTheGuideSays() throws GeneralSecurityException {
        assertThat(prose("GitHub"))
                .contains(
                        ("`%s` is `sha256=` and the HMAC-SHA256 of the body, in hex, with the"
                             + " secret as the key. The older header `%s`, with SHA-1, is not"
                             + " accepted.")
                                .formatted(
                                        GitHubVerifier.SIGNATURE_HEADER,
                                        GitHubVerifier.OLDER_SIGNATURE_HEADER))
                .contains(
                        "`%s` is the id of the delivery."
                                .formatted(GitHubVerifier.DELIVERY_HEADER));

        byte[] secret = "a secret of the guide".getBytes(UTF_8);
        GitHubVerifier verifier = new GitHubVerifier();
        String signature = "sha256=" + hex(hmac("HmacSHA256", secret, BODY));
        String older = "sha1=" + hex(hmac("HmacSHA1", secret, BODY));

        assertThat(
                        verifier.verify(
                                        request(GitHubVerifier.SIGNATURE_HEADER, signature),
                                        secret,
                                        null)
                                .isVerified())
                .isTrue();
        assertThat(
                        verifier.verify(
                                        request(GitHubVerifier.OLDER_SIGNATURE_HEADER, older),
                                        secret,
                                        null)
                                .isVerified())
                .isFalse();
    }

    @Test
    void stripeIsCheckedAsTheGuideSays() throws GeneralSecurityException {
        long tolerance = StripeVerifier.DEFAULT_TOLERANCE_SECONDS;
        assertThat(prose("Stripe"))
                .contains(
                        ("`%s` has a timestamp, `t`, and a signature, `v1`: the HMAC-SHA256 of the"
                                        + " timestamp, a full stop and the body, in hex, with the"
                                        + " signing secret as the key.")
                                .formatted(StripeVerifier.SIGNATURE_HEADER))
                .contains("copy all of it, `whsec_` too,")
                .contains("The timestamp is at most %d seconds away".formatted(tolerance));

        byte[] secret = "whsec_a_secret_of_the_guide".getBytes(UTF_8);
        byte[] withoutItsStart = "a_secret_of_the_guide".getBytes(UTF_8);
        long now = NOW.getEpochSecond();

        assertThat(stripe(secret, secret, now - tolerance)).as("earlier").isTrue();
        assertThat(stripe(secret, secret, now + tolerance)).as("later").isTrue();
        assertThat(stripe(secret, secret, now - tolerance - 1)).as("too early").isFalse();
        assertThat(stripe(secret, secret, now + tolerance + 1)).as("too late").isFalse();
        assertThat(stripe(withoutItsStart, secret, now)).as("whsec_ is part of the key").isFalse();
    }

    @Test
    void hmacTakesTheHashesAndTheEncodingsThatTheGuideOffers() {
        String hmacSection = section(HMAC_SECTION);
        List<String> hashes = choices(hmacSection, "**Hash**", "The hash of the HMAC: ");
        List<String> encodings = choices(hmacSection, "**Encoding**", "written: as ");
        ApiGuide api = ApiGuide.read().orElseThrow();
        String options = "### The options of the hmac verifier";

        assertThat(hashes)
                .containsExactlyInAnyOrderElementsOf(
                        inBackticks(api.meanings(options).get("algorithm")));
        assertThat(encodings)
                .containsExactlyInAnyOrderElementsOf(
                        inBackticks(api.meanings(options).get("encoding")));
        HmacVerifier verifier = new HmacVerifier();
        for (String hash : hashes) {
            for (String encoding : encodings) {
                assertThatCode(() ->
                                verifier.checkConfig(
                                        JsonMapper.shared()
                                                .createObjectNode()
                                                .put("header", "X-Signature")
                                                .put("algorithm", hash)
                                                .put("encoding", encoding)))
                        .doesNotThrowAnyException();
            }
        }
    }

    @Test
    void exampleOfHmacTakesWhatItsSenderSends() throws GeneralSecurityException {
        assertThat(prose(HMAC_SECTION))
                .contains(
                        "A sender that sends `X-Signature: sha256=` and the HMAC-SHA256 of the body"
                                + " in hex, for example, needs **Header** `X-Signature`, **Hash**"
                                + " SHA-256, **Encoding** Hex and **Prefix** `sha256=`.");

        byte[] secret = "a secret of the guide".getBytes(UTF_8);
        String value = "sha256=" + hex(hmac("HmacSHA256", secret, BODY));
        var config =
                JsonMapper.shared()
                        .createObjectNode()
                        .put("header", "X-Signature")
                        .put("algorithm", "sha256")
                        .put("encoding", "hex")
                        .put("prefix", "sha256=");

        assertThat(
                        new HmacVerifier()
                                .verify(request("X-Signature", value), secret, config)
                                .isVerified())
                .isTrue();
    }

    /** Whether a Stripe source with {@code secret} takes a webhook signed with {@code key}. */
    private static boolean stripe(byte[] key, byte[] secret, long timestamp)
            throws GeneralSecurityException {
        byte[] signed = (timestamp + "." + new String(BODY, UTF_8)).getBytes(UTF_8);
        String header = "t=" + timestamp + ",v1=" + hex(hmac("HmacSHA256", key, signed));
        StripeVerifier verifier = new StripeVerifier(Clock.fixed(NOW, ZoneOffset.UTC));
        return verifier.verify(request(StripeVerifier.SIGNATURE_HEADER, header), secret, null)
                .isVerified();
    }

    /**
     * The choices that a row of the table of the {@code hmac} verifier names, as the API names
     * them: SHA-256 is {@code sha256}.
     */
    private static List<String> choices(String section, String field, String before) {
        String row =
                section.lines()
                        .filter(line -> line.startsWith("| " + field + " |"))
                        .findFirst()
                        .orElseThrow();
        String named = row.substring(row.indexOf(before) + before.length(), row.lastIndexOf('.'));
        List<String> choices = new ArrayList<>();
        for (String choice : named.split(" or as | or |, ")) {
            choices.add(choice.replace("-", "").toLowerCase(Locale.ROOT));
        }
        return choices;
    }

    /** The text below a heading of the second level, up to the next one. */
    private String section(String heading) {
        int start = guide.indexOf("\n## " + heading + "\n");
        assertThat(start).as("the guide has a section %s", heading).isPositive();
        int end = guide.indexOf("\n## ", start + 1);
        return guide.substring(start, end < 0 ? guide.length() : end);
    }

    /** A section in one line, so that a sentence is found wherever its lines end. */
    private String prose(String heading) {
        return section(heading).replaceAll("\\s+", " ");
    }

    private static List<String> inBackticks(String text) {
        List<String> found = new ArrayList<>();
        Matcher inBackticks = Pattern.compile("`([^`]+)`").matcher(text);
        while (inBackticks.find()) {
            found.add(inBackticks.group(1));
        }
        return found;
    }

    private static WebhookRequest request(String header, String value) {
        return new WebhookRequest(List.of(new Header(header, value)), BODY);
    }

    private static byte[] hmac(String algorithm, byte[] key, byte[] data)
            throws GeneralSecurityException {
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(key, algorithm));
        return mac.doFinal(data);
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
