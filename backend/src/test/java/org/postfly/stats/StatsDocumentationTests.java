package org.postfly.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.stats.Stats.AtDestination;
import org.postfly.stats.Stats.Failed;
import org.postfly.stats.Stats.Queue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps what {@code docs/deliveries.md} says about the stats honest: the answer that it shows must
 * have the fields of the answer that the code gives, and numbers that add up.
 */
class StatsDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "deliveries.md");
    private static final Pattern EXAMPLE =
            Pattern.compile(
                    "## What waits and what failed\\n.*?```json\\n(.*?)```", Pattern.DOTALL);

    private final JsonMapper json = JsonMapper.builder().build();
    private JsonNode example;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/deliveries.md is not next to the backend folder");
        Matcher found = EXAMPLE.matcher(Files.readString(GUIDE));
        assertThat(found.find()).as("the guide shows an answer of the stats").isTrue();
        example = json.readTree(found.group(1));
    }

    @Test
    void answerInTheGuideHasTheFieldsOfTheAnswerOfTheCode() {
        Instant moment = Instant.parse("2026-03-01T12:00:00Z");
        JsonNode real =
                json.valueToTree(
                        new Stats(
                                new Queue(1, 2, 3),
                                new Failed(
                                        4,
                                        List.of(
                                                new AtDestination(
                                                        UUID.randomUUID(), 4, moment, moment)))));

        assertThat(fieldsOf(example)).isEqualTo(fieldsOf(real));
    }

    @Test
    void numbersInTheGuideAddUp() {
        long total = 0;
        for (JsonNode row : example.get("failed").get("byDestination")) {
            total += row.get("count").longValue();
            assertThat(Instant.parse(row.get("firstFailedAt").stringValue()))
                    .isBeforeOrEqualTo(Instant.parse(row.get("lastFailedAt").stringValue()));
        }

        assertThat(example.get("failed").get("total").longValue()).isEqualTo(total);
    }

    /** The names of the fields, in their order, with those of what is inside them. */
    private static List<String> fieldsOf(JsonNode node) {
        List<String> fields = new ArrayList<>();
        collect("", node, fields);
        return fields;
    }

    private static void collect(String path, JsonNode node, List<String> fields) {
        if (node.isObject()) {
            node.properties()
                    .forEach(field -> {
                        fields.add(path + field.getKey() + ": " + field.getValue().getNodeType());
                        collect(path + field.getKey() + ".", field.getValue(), fields);
                    });
        } else if (node.isArray() && !node.isEmpty()) {
            collect(path + "[].", node.get(0), fields);
        }
    }
}
