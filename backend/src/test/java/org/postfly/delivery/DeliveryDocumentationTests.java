package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.destinations.Destination;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Keeps {@code docs/deliveries.md} honest: the headers it lists, the signature it shows and the
 * limits it names must be the ones of the code.
 */
class DeliveryDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "deliveries.md");
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");
    private static final Pattern SIGNATURE =
            Pattern.compile("^Postfly-Signature: (\\S+)$", Pattern.MULTILINE);

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/deliveries.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void headersThatAreNotPassedOnAreTheOnesOfTheCode() {
        Set<String> ofTheCode = new TreeSet<>(OutboundHeaders.OF_THE_CONNECTION);
        ofTheCode.addAll(OutboundHeaders.OF_THE_SENDER);
        ofTheCode.addAll(OutboundHeaders.OF_POSTFLY);
        ofTheCode.add(OutboundHeaders.COOKIE);

        List<String> inTheGuide = new ArrayList<>();
        for (String name : firstColumnOf("### 1. The headers of the event")) {
            inTheGuide.add(name.toLowerCase(Locale.ROOT));
        }

        assertThat(inTheGuide).containsExactlyInAnyOrderElementsOf(ofTheCode);
    }

    @Test
    void destinationCanSetACookieAndNothingElseOfThatTable() {
        for (String name : firstColumnOf("### 1. The headers of the event")) {
            byte[] headers = ("{\"" + name + "\": \"value\"}").getBytes(StandardCharsets.UTF_8);

            if (name.equals("Cookie")) {
                assertThatCode(() -> OutboundHeaders.ofDestination(headers))
                        .doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> OutboundHeaders.ofDestination(headers))
                        .as(name)
                        .isInstanceOf(UnusableDestinationException.class)
                        .hasMessageContaining("cannot be set");
            }
        }
    }

    @Test
    void headersOfPostflyAreTheOnesOfTheCode() {
        assertThat(firstColumnOf("### 3. The headers of Postfly"))
                .containsExactly(
                        OutboundHeaders.EVENT_ID,
                        OutboundHeaders.DELIVERY_ID,
                        OutboundHeaders.ATTEMPT,
                        OutboundHeaders.IDEMPOTENCY_KEY,
                        OutboundHeaders.SIGNATURE,
                        OutboundHeaders.TEST);
    }

    @Test
    void testRequestInTheGuideIsTheOneThatTheCodeSends() {
        int start = guide.indexOf("## A test request\n");
        assertThat(start).isNotNegative();
        String section = guide.substring(start);
        int length = DeliverySender.TEST_BODY.getBytes(StandardCharsets.UTF_8).length;

        int from = section.indexOf("```http\n") + "```http\n".length();
        String[] example = section.substring(from, section.indexOf("\n```", from)).split("\n\n", 2);

        assertThat(example[0].lines())
                .containsExactlyInAnyOrder(
                        DeliverySender.TEST_METHOD + " /hooks/billing HTTP/1.1",
                        "Content-Type: application/json",
                        "Authorization: Bearer the-token-of-the-destination",
                        OutboundHeaders.TEST + ": " + OutboundHeaders.TEST_VALUE,
                        "Connection: close",
                        "Host: billing.example.com",
                        "Content-Length: " + length,
                        "User-Agent: " + DeliverySender.USER_AGENT);
        assertThat(example[1]).isEqualTo(DeliverySender.TEST_BODY);
        assertThat(section).contains("the header `Postfly-Test: true`");
        assertThat(section)
                .as("a test request names no event and no delivery")
                .doesNotContain(OutboundHeaders.EVENT_ID)
                .doesNotContain(OutboundHeaders.DELIVERY_ID)
                .doesNotContain(OutboundHeaders.ATTEMPT + ":")
                .doesNotContain(OutboundHeaders.IDEMPOTENCY_KEY);
        assertThat(guide).contains("[a test request](#a-test-request)");
    }

    @Test
    void signatureInTheGuideIsTheOneThatTheCodeMakes() {
        assertThat(guide)
                .contains(
                        "the signature of the body `{\"type\": \"test\"}` with the secret `s3cret`")
                .contains("printf '1700000000.{\"type\": \"test\"}' | openssl dgst");
        String ofTheCode =
                DeliverySignature.of(
                        "s3cret".getBytes(StandardCharsets.UTF_8),
                        Instant.ofEpochSecond(1_700_000_000),
                        "{\"type\": \"test\"}".getBytes(StandardCharsets.UTF_8));

        List<String> inTheGuide = new ArrayList<>();
        Matcher shown = SIGNATURE.matcher(guide);
        while (shown.find()) {
            inTheGuide.add(shown.group(1));
        }

        assertThat(inTheGuide).as("in the example request and where it is explained").hasSize(2);
        assertThat(inTheGuide).containsOnly(ofTheCode);
    }

    @Test
    void limitsInTheGuideAreTheOnesOfTheCode() {
        int timeoutSeconds = new Destination("Billing", "http://127.0.0.1/").getTimeoutMs() / 1000;

        assertThat(guide)
                .contains("the first " + ResponseSnippet.BYTES / 1024 + " KB of the body")
                .contains("more than " + DeliverySender.MAX_ANSWER_HEADERS + " headers")
                .contains(
                        "a header line of more than "
                                + DeliverySender.MAX_ANSWER_LINE / 1024
                                + " KB")
                .contains("which is " + timeoutSeconds + " seconds unless you change it")
                .contains("`User-Agent: " + DeliverySender.USER_AGENT + "`");
    }

    @Test
    void whatTheGuidesSayAboutTheWorkerIsWhatTheCodeDoes() throws IOException {
        String configuration = Files.readString(GUIDE.resolveSibling("configuration.md"));
        MockEnvironment defaults = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(defaults.getPropertySources()::addLast);
        int atOnce = new Destination("Billing", "http://127.0.0.1/").getMaxConcurrency();

        assertThat(configuration)
                .contains(
                        "| `POSTFLY_WORKER_CONCURRENCY` | `"
                                + defaults.getProperty("postfly.worker.concurrency")
                                + "` |")
                .contains(
                        "| `POSTFLY_WORKER_POLL_INTERVAL_MS` | `"
                                + defaults.getProperty("postfly.worker.poll-interval-ms")
                                + "` |")
                .contains(
                        "| `POSTFLY_WORKER_ENABLED` | `"
                                + defaults.getProperty("postfly.worker.enabled")
                                + "` |")
                .contains("which is " + atOnce + " unless you change it")
                .contains("deliveries.md#when-a-delivery-is-sent");
        assertThat(guide)
                .contains("## When a delivery is sent\n")
                .contains("which is " + atOnce + " unless you change it")
                .contains("configuration.md#the-delivery-worker");
        assertThat(configuration).contains("## The delivery worker\n");
    }

    @Test
    void whatTheGuidesSayAboutAnAttemptThatWasCutOffIsWhatTheCodeDoes() throws IOException {
        String configuration = Files.readString(GUIDE.resolveSibling("configuration.md"));
        String retries = Files.readString(GUIDE.resolveSibling("retries.md"));
        long timeout = new Destination("Billing", "http://127.0.0.1/").getTimeoutMs() / 1000;
        long margin = DeliveryWorker.LEASE_MARGIN.toSeconds();
        long interval = DeliveryWorker.PUT_BACK_INTERVAL.toSeconds();
        long held = timeout + margin;
        // As it reads, without the line breaks of the file and the marks of a quotation.
        String text = guide.replace("\n> ", " ").replaceAll("\\s+", " ");

        assertThat(text)
                .contains("## When an attempt is cut off ")
                .contains("[an attempt is cut off](#when-an-attempt-is-cut-off)")
                .contains(
                        "That is the timeout of the destination plus "
                                + margin
                                + " seconds: "
                                + held
                                + " seconds from the start of the attempt, with a timeout of "
                                + timeout
                                + " seconds.")
                .contains("when it starts and every " + interval + " seconds after that")
                .contains(
                        "with a timeout of "
                                + timeout
                                + " seconds, an attempt that was cut off is made again "
                                + held
                                + " to "
                                + (held + interval)
                                + " seconds after it began")
                .contains("what went wrong: " + DeliveryRepository.ATTEMPT_CUT_OFF + " ");
        assertThat(configuration).contains("(deliveries.md#when-an-attempt-is-cut-off)");
        assertThat(retries).contains("(deliveries.md#when-an-attempt-is-cut-off)");
    }

    /** The texts in backticks in the first column of the first table below the heading. */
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
