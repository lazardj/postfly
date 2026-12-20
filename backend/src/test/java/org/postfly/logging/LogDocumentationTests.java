package org.postfly.logging;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Keeps what the guide says about the JSON log honest: the setting, its values and the fields of
 * the log context. {@code JsonLogTests} holds the example to a line that Postfly wrote.
 */
class LogDocumentationTests {

    private static final Path GUIDE = Path.of("../docs/configuration.md");
    private static final Pattern IN_BACKTICKS = Pattern.compile("`([^`]+)`");

    private String guide;

    /** The section about the log, with each run of white space as one space. */
    private String section;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
        int start = guide.indexOf("\n## The log\n");
        assertThat(start).as("the section about the log").isNotNegative();
        int end = guide.indexOf("\n## ", start + 1);
        section = guide.substring(start, end < 0 ? guide.length() : end).replaceAll("\\s+", " ");
    }

    @Test
    void rowOfTheSettingHasTheDefaultAndTheValues() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        Matcher row =
                Pattern.compile(
                                "^\\| `"
                                        + LogFormat.VARIABLE
                                        + "` \\| `([^`]+)` \\| Form of the log: `([^`]+)`, or"
                                        + " `([^`]+)` for",
                                Pattern.MULTILINE)
                        .matcher(guide);

        assertThat(row.find()).as("the row of " + LogFormat.VARIABLE).isTrue();
        assertThat(row.group(1)).isEqualTo(environment.getProperty(LogFormat.PROPERTY));
        assertThat(LogFormat.parse(row.group(2))).isEqualTo(LogFormat.TEXT);
        assertThat(LogFormat.parse(row.group(3))).isEqualTo(LogFormat.JSON);
    }

    @Test
    void sectionTurnsTheJsonLogOnAsPostflyTakesIt() {
        Matcher setting = Pattern.compile("`" + LogFormat.VARIABLE + "=(\\w+)`").matcher(section);

        assertThat(setting.find()).isTrue();
        assertThat(LogFormat.parse(setting.group(1))).isEqualTo(LogFormat.JSON);
    }

    @Test
    void fieldsOfTheLogContextAreThoseOfTheCode() {
        String sentence = "has their ids as fields of their own: ";
        int from = section.indexOf(sentence);
        assertThat(from).as(sentence).isNotNegative();

        assertThat(inBackticks(section.substring(from, section.indexOf('.', from))))
                .isEqualTo(LogContext.FIELDS);
    }

    /** What the list says that each kind of line has is a field of the log context. */
    @Test
    void listNamesNoOtherField() {
        int from = section.indexOf("- The lines of a webhook");
        int to = section.indexOf("An entry with an error");
        assertThat(from).isNotNegative();
        assertThat(to).isGreaterThan(from);

        for (String named : inBackticks(section.substring(from, to))) {
            if (!named.startsWith("/")) {
                assertThat(LogContext.FIELDS).as(named).contains(named);
            }
        }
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
