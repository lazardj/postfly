package org.postfly.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.postfly.TestData;
import org.postfly.ingest.IngestService;
import org.postfly.sources.Source;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A Postfly with {@code POSTFLY_LOG_FORMAT=json}, which is a process of its own: the log is set up
 * once for a whole JVM, and the tests share theirs. It runs on the database of the tests, gets one
 * webhook that is too large and stops again. The tests look at what it wrote.
 */
@IntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JsonLogTests {

    private static final Duration SOON = Duration.ofSeconds(90);

    private static final Path GUIDE = Path.of("../docs/configuration.md");

    private static final JsonMapper JSON = JsonMapper.shared();

    private static final Pattern PORT = Pattern.compile("Tomcat started on port (\\d+)");

    @Autowired private TestData data;

    @Autowired private JdbcConnectionDetails database;

    private Source source;

    /** The lines of the standard output of the process, which has the log. */
    private final List<String> out = new CopyOnWriteArrayList<>();

    /** The lines of the standard error, to show when something goes wrong. */
    private final List<String> err = new CopyOnWriteArrayList<>();

    @BeforeAll
    void runAPostflyWithAJsonLog() throws Exception {
        data.deleteEverything();
        source = data.source("orders");
        List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                PostflyApplication.class.getName()));
        SecondPostfly.settings(database)
                .forEach((name, value) -> command.add("--" + name + "=" + value));
        ProcessBuilder builder = new ProcessBuilder(command);
        // As the guide says to set them.
        builder.environment().put("POSTFLY_LOG_FORMAT", "json");
        builder.environment().put("POSTFLY_INGEST_MAX_BODY_BYTES", "16");
        Process postfly = builder.start();
        Thread outReader = Thread.ofVirtual().start(() -> collect(postfly.getInputStream(), out));
        Thread errReader = Thread.ofVirtual().start(() -> collect(postfly.getErrorStream(), err));
        try {
            Matcher port = PORT.matcher(await(postfly, "Tomcat started on port"));
            assertThat(port.find()).isTrue();
            await(postfly, "Started PostflyApplication");
            HttpResponse<Void> answer =
                    HttpClient.newHttpClient()
                            .send(
                                    HttpRequest.newBuilder(
                                                    URI.create(
                                                            "http://127.0.0.1:"
                                                                    + port.group(1)
                                                                    + "/in/orders"))
                                            .POST(
                                                    HttpRequest.BodyPublishers.ofString(
                                                            "{\"type\": \"too large to take\"}"))
                                            .build(),
                                    HttpResponse.BodyHandlers.discarding());
            assertThat(answer.statusCode()).isEqualTo(413);
            await(postfly, "A webhook was rejected");
        } finally {
            postfly.destroy();
            if (!postfly.waitFor(30, TimeUnit.SECONDS)) {
                postfly.destroyForcibly();
            }
            outReader.join();
            errReader.join();
        }
    }

    /** The other tests count on a database without the source of these. */
    @AfterAll
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void everyLineOfTheLogIsAJsonObject() {
        assertThat(out).hasSizeGreaterThan(10);
        for (String line : out) {
            JsonNode entry = JSON.readTree(line);
            assertThat(entry.isObject()).as(line).isTrue();
            assertThat(entry.path("@timestamp").isString()).as(line).isTrue();
            assertThat(entry.path("log").path("level").isString()).as(line).isTrue();
            assertThat(entry.path("log").path("logger").isString()).as(line).isTrue();
            assertThat(entry.path("message").isString()).as(line).isTrue();
        }
    }

    /** JSON from the first line: the log is set up before anything is logged. */
    @Test
    void firstLineIsThatOfTheStart() {
        assertThat(JSON.readTree(out.getFirst()).path("message").asString())
                .startsWith("Starting PostflyApplication");
    }

    @Test
    void lineOfARejectedWebhookHasItsSourceAsAField() {
        JsonNode line = rejected();

        assertThat(line.path("log").path("logger").asString())
                .isEqualTo(IngestService.class.getName());
        assertThat(line.path(LogContext.SOURCE_ID).asString()).isEqualTo(source.getId().toString());
        assertThat(line.path("message").asString())
                .isEqualTo(
                        "A webhook was rejected (source id "
                                + source.getId()
                                + "): The body is larger than 16 bytes.");
    }

    /** The example of the guide is such a line, with its fields and nothing else. */
    @Test
    void exampleOfTheGuideHasTheFieldsOfARealLine() throws IOException {
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        String guide = Files.readString(GUIDE);
        int section = guide.indexOf("\n## The log\n");
        assertThat(section).as("the section about the log").isNotNegative();
        int start = guide.indexOf("```json\n", section);
        assertThat(start).as("the example in the section").isPositive();
        int end = guide.indexOf("\n```", start + 1);
        JsonNode example = JSON.readTree(guide.substring(start + "```json\n".length(), end));

        assertThat(fields(example)).isEqualTo(fields(rejected()));
        assertThat(example.path("message").asString())
                .startsWith(
                        "A webhook was rejected (source id "
                                + example.path(LogContext.SOURCE_ID).asString()
                                + "): ");
    }

    private JsonNode rejected() {
        return out.stream()
                .map(JSON::readTree)
                .filter(line -> line.path("message").asString().startsWith("A webhook was"))
                .findFirst()
                .orElseThrow();
    }

    /** The paths of the fields that have a value, such as {@code log.level}. */
    private static Set<String> fields(JsonNode node) {
        Set<String> paths = new TreeSet<>();
        node.properties()
                .forEach(field -> {
                    if (field.getValue().isObject()) {
                        fields(field.getValue())
                                .forEach(inner -> paths.add(field.getKey() + "." + inner));
                    } else {
                        paths.add(field.getKey());
                    }
                });
        return paths;
    }

    /** Waits for a line of the log that has the text, and returns it. */
    private String await(Process postfly, String text) {
        long deadline = System.nanoTime() + SOON.toNanos();
        while (System.nanoTime() - deadline < 0) {
            for (String line : out) {
                if (line.contains(text)) {
                    return line;
                }
            }
            if (!postfly.isAlive()) {
                break;
            }
            LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
        }
        throw new AssertionError(
                "No line has \""
                        + text
                        + "\". The output:\n"
                        + String.join("\n", out)
                        + "\nThe errors:\n"
                        + String.join("\n", err));
    }

    private static void collect(InputStream stream, List<String> lines) {
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            reader.lines().forEach(lines::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
