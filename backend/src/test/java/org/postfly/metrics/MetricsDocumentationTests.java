package org.postfly.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestData;
import org.postfly.delivery.DeliveryState;
import org.postfly.sources.DedupeMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Keeps what the guide says about the metrics honest: the metrics of its table, their labels and
 * the values of these must be those that Postfly answers, and the token that it describes must be
 * the one that Postfly takes.
 */
@IntegrationTest
class MetricsDocumentationTests {

    private static final Path GUIDE = Path.of("../docs/configuration.md");
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");
    private static final Pattern ROW =
            Pattern.compile("^\\| `(postfly_[a-z_]+)` \\| ([^|]+) \\|", Pattern.MULTILINE);
    private static final Pattern TYPE = Pattern.compile("^# TYPE (postfly_\\w+) (\\w+)$");
    private static final Pattern SAMPLE = Pattern.compile("^(postfly_\\w+)(?:\\{(.*)\\})? \\S+$");
    private static final Pattern LABEL = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    @Value("${POSTFLY_METRICS_TOKEN}")
    private String token;

    @Value("${postfly.ingest.max-body-bytes}")
    private int maxBodyBytes;

    private String guide;

    /** The section about the metrics, as it is written. */
    private String section;

    /** The same, with each run of white space as one space. */
    private String flat;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
        int start = guide.indexOf("\n## Metrics\n");
        assertThat(start).as("the section about the metrics").isNotNegative();
        int end = guide.indexOf("\n## ", start + 1);
        section = guide.substring(start, end < 0 ? guide.length() : end);
        flat = section.replaceAll("\\s+", " ");
        data.deleteEverything();
    }

    @Test
    void tableHasEveryMetricOfPostflyWithItsLabels() {
        Scrape scrape = scrapeAfterAWebhookOfEveryResult();

        Map<String, Set<String>> table = new TreeMap<>();
        Matcher row = ROW.matcher(section);
        while (row.find()) {
            Set<String> labels = new TreeSet<>();
            if (!row.group(2).trim().equals("none")) {
                labels.addAll(inBackticks(row.group(2)));
            }
            table.put(row.group(1), labels);
        }

        assertThat(table).isEqualTo(scrape.labelsByMetric());
        assertThat(table).hasSize(5);
    }

    @Test
    void valuesOfTheLabelsAreThoseThatPostflyAnswers() {
        Scrape scrape = scrapeAfterAWebhookOfEveryResult();

        List<String> states = inBackticksAfter("`state` is");
        assertThat(states)
                .containsExactlyInAnyOrder(
                        Arrays.stream(DeliveryState.values())
                                .map(state -> state.name().toLowerCase(Locale.ROOT))
                                .toArray(String[]::new));
        assertThat(scrape.valuesOf("postfly_deliveries_total", "state"))
                .containsExactlyInAnyOrderElementsOf(states);
        assertThat(scrape.valuesOf("postfly_events_received_total", "result"))
                .containsExactlyInAnyOrderElementsOf(inBackticksAfter("`result` is"));
    }

    @Test
    void bucketsAreThoseThatTheGuideSays() {
        List<String> bounds = scrape().valuesOf("postfly_delivery_duration_seconds", "le");

        assertThat(bounds.getFirst()).isEqualTo("0.005");
        assertThat(bounds.get(bounds.size() - 2)).isEqualTo("60.0");
        assertThat(bounds.getLast()).isEqualTo("+Inf");
        assertThat(flat).contains("Its buckets go from 5 milliseconds to 60 seconds");
    }

    @Test
    void tokenIsTheOneThatPostflyTakes() {
        Matcher row =
                Pattern.compile(
                                "^\\| `" + MetricsToken.VARIABLE + "` \\| (\\w+) \\|",
                                Pattern.MULTILINE)
                        .matcher(guide);
        assertThat(row.find()).as("the row of " + MetricsToken.VARIABLE).isTrue();
        assertThat(row.group(1)).isEqualTo("empty");

        assertThat(flat)
                .contains("It must have %d characters or more".formatted(MetricsToken.SHORTEST))
                .contains("as `openssl rand -hex 32` prints it");
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        assertThat(MetricsToken.parse(HexFormat.of().formatHex(random)).isSet()).isTrue();
    }

    /** What a reader copies: the path of the scrape, and the queries, with names that are there. */
    @Test
    void examplesNameWhatPostflyAnswers() {
        assertThat(section).contains("metrics_path: /actuator/prometheus\n");
        Set<String> names = scrape().labelsByMetric().keySet();
        List<String> queries = new ArrayList<>();
        Matcher found = Pattern.compile("`([a-z]+\\([^`]+)`").matcher(flat);
        while (found.find()) {
            queries.add(found.group(1));
        }
        assertThat(queries).hasSize(2);
        for (String query : queries) {
            Matcher name = Pattern.compile("postfly_\\w+").matcher(query);
            assertThat(name.find()).as(query).isTrue();
            assertThat(names).as(query).contains(name.group());
        }
    }

    /** A source whose webhooks are accepted, are duplicates, and are rejected for their size. */
    private Scrape scrapeAfterAWebhookOfEveryResult() {
        data.source(
                "docs-metrics",
                "Docs",
                "none",
                data.json("{}"),
                null,
                DedupeMode.BODY_HASH,
                null,
                true);
        byte[] body = "{\"type\": \"order.paid\"}".getBytes();
        for (byte[] sent : List.of(body, body, new byte[maxBodyBytes + 1])) {
            mvc.post()
                    .uri("/in/docs-metrics")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(sent)
                    .exchange();
        }
        return scrape();
    }

    private Scrape scrape() {
        MvcTestResult result =
                mvc.get()
                        .uri("/actuator/prometheus")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .exchange();
        assertThat(result).hasStatusOk();
        try {
            return new Scrape(result.getResponse().getContentAsString());
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** The metrics of Postfly in an answer of {@code /actuator/prometheus}. */
    private record Scrape(String text) {

        /**
         * Every metric of Postfly by its name, with the names of its labels. The parts of a
         * histogram are its own: its buckets ({@code le}), and the largest value that Micrometer
         * adds next to it.
         */
        Map<String, Set<String>> labelsByMetric() {
            Map<String, String> types = new TreeMap<>();
            for (String line : text.lines().toList()) {
                Matcher type = TYPE.matcher(line);
                if (type.matches()) {
                    types.put(type.group(1), type.group(2));
                }
            }
            Map<String, Set<String>> metrics = new TreeMap<>();
            types.forEach((name, type) -> {
                if (!(name.endsWith("_max") && "histogram".equals(types.get(stripMax(name))))) {
                    metrics.put(name, new TreeSet<>());
                }
            });
            for (String line : text.lines().toList()) {
                Matcher sample = SAMPLE.matcher(line);
                if (sample.matches() && sample.group(2) != null) {
                    String name = familyOf(sample.group(1), metrics.keySet());
                    if (name != null) {
                        for (String label : labels(sample.group(2)).keySet()) {
                            if (!label.equals("le")) {
                                metrics.get(name).add(label);
                            }
                        }
                    }
                }
            }
            return metrics;
        }

        /** The values of a label of a metric, in the order of the answer. */
        List<String> valuesOf(String metric, String label) {
            List<String> values = new ArrayList<>();
            for (String line : text.lines().toList()) {
                Matcher sample = SAMPLE.matcher(line);
                if (sample.matches()
                        && sample.group(2) != null
                        && metric.equals(familyOf(sample.group(1), Set.of(metric)))) {
                    String value = labels(sample.group(2)).get(label);
                    if (value != null && !values.contains(value)) {
                        values.add(value);
                    }
                }
            }
            return values;
        }

        private static String familyOf(String sample, Set<String> names) {
            for (String suffix : List.of("", "_bucket", "_count", "_sum")) {
                if (sample.endsWith(suffix)) {
                    String name = sample.substring(0, sample.length() - suffix.length());
                    if (names.contains(name)) {
                        return name;
                    }
                }
            }
            return null;
        }

        private static String stripMax(String name) {
            return name.substring(0, name.length() - "_max".length());
        }

        private static Map<String, String> labels(String text) {
            Map<String, String> labels = new TreeMap<>();
            Matcher label = LABEL.matcher(text);
            while (label.find()) {
                labels.put(label.group(1), label.group(2));
            }
            return labels;
        }
    }

    /** The values in backticks in the rest of the sentence that starts so. */
    private List<String> inBackticksAfter(String start) {
        int from = flat.indexOf(start);
        assertThat(from).as(start).isNotNegative();
        String rest = flat.substring(from + start.length(), flat.indexOf('.', from));
        List<String> values = inBackticks(rest);
        assertThat(values).as("the values of the sentence").isNotEmpty();
        return values;
    }

    private static List<String> inBackticks(String text) {
        List<String> values = new ArrayList<>();
        Matcher quoted = IN_BACKTICKS.matcher(text);
        while (quoted.find()) {
            values.add(quoted.group(1));
        }
        return values;
    }
}
