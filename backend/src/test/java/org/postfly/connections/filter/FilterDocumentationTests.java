package org.postfly.connections.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Keeps {@code docs/filters.md} honest: every example in it must be a set of rules that works. */
class FilterDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "filters.md");
    private static final Pattern JSON_BLOCK = Pattern.compile("```json\\n(.*?)```", Pattern.DOTALL);

    @Test
    void everyExampleInTheDocumentationIsAccepted() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/filters.md is not next to the backend folder");
        List<String> examples = new ArrayList<>();
        Matcher matcher = JSON_BLOCK.matcher(Files.readString(GUIDE));
        while (matcher.find()) {
            examples.add(matcher.group(1));
        }

        assertThat(examples).hasSizeGreaterThanOrEqualTo(5);
        for (String example : examples) {
            assertThatCode(() -> FilterRules.parse(JsonMapper.shared().readTree(example)))
                    .as(example)
                    .doesNotThrowAnyException();
        }
    }
}
