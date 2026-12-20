package org.postfly.instance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps what the guides and the Compose file say about the public URL honest: the name, the default
 * and the examples are those of the code.
 */
class InstanceDocumentationTests {

    private static final Path SETTINGS = Path.of("..", "docs", "configuration.md");
    private static final Path API = Path.of("..", "docs", "api.md");
    private static final Path COMPOSE = Path.of("..", "deploy", "compose.yml");
    private static final Pattern EXAMPLE =
            Pattern.compile("\\b" + PublicUrl.VARIABLE + "=(\\S+?)[.`]?(?:\\s|$)");

    private String settings;
    private String byItself;
    private String daysByThemselves;

    @BeforeEach
    void readTheGuideAndTheSettings() throws IOException {
        // The files are there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(SETTINGS), "docs/ is not next to the backend folder");
        settings = Files.readString(SETTINGS);
        MockEnvironment nothingSet = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(nothingSet.getPropertySources()::addLast);
        byItself = nothingSet.getProperty("postfly.public-url");
        daysByThemselves = nothingSet.getProperty("postfly.retention.days");
    }

    @Test
    void settingIsInTheTableOfSettingsWithWhatItIsByItself() {
        assertThat(byItself).isEqualTo("http://localhost:8080");
        assertThat(settings).contains("\n| `" + PublicUrl.VARIABLE + "` | `" + byItself + "` | ");
    }

    @Test
    void exampleOfTheGuideIsAnAddressThatIsTaken() {
        List<String> examples = examplesOf(section());

        assertThat(examples).containsExactly("https://postfly.example.com");
        assertThat(PublicUrl.parse(examples.getFirst()).value()).isEqualTo(examples.getFirst());
    }

    @Test
    void guideSaysWhatAnAddressCanHaveAsTheCodeHasIt() {
        String section = section().replaceAll("\\s+", " ");

        assertThat(section)
                .contains("The address starts with `http://` or `https://`.")
                .contains("It can have a port, and a path if your proxy puts Postfly below one.")
                .contains("A slash at its end is left out.")
                .contains("no user name, no password, no query string and no fragment")
                .contains("Postfly does not start and says why");
        assertThat(PublicUrl.parse("https://example.test:8443/postfly/").value())
                .isEqualTo("https://example.test:8443/postfly");
    }

    @Test
    void guideToTheApiShowsAnAnswerWithTheFieldsOfTheAnswer() throws IOException {
        Matcher shown =
                Pattern.compile("## The instance\\n.*?```json\\n(.*?)```", Pattern.DOTALL)
                        .matcher(Files.readString(API));
        assertThat(shown.find()).as("the guide shows an answer").isTrue();
        JsonNode example = JsonMapper.shared().readTree(shown.group(1));
        List<String> fields = new ArrayList<>();
        example.propertyNames().forEach(fields::add);

        assertThat(fields)
                .containsExactlyElementsOf(
                        Arrays.stream(InstanceView.class.getRecordComponents())
                                .map(component -> component.getName())
                                .toList());
        String publicUrl = example.get("publicUrl").stringValue();
        assertThat(PublicUrl.parse(publicUrl).value()).isEqualTo(publicUrl);
        assertThat(example.get("version").stringValue()).matches("\\d+\\.\\d+\\.\\d+");
        // The days of an instance where nothing is set.
        assertThat(example.get("retentionDays").isInt()).isTrue();
        assertThat(example.get("retentionDays").asString()).isEqualTo(daysByThemselves);
    }

    @Test
    void composeFileHandsTheAddressOnAndHasTheSameOneByItself() throws IOException {
        String compose = Files.readString(COMPOSE);

        assertThat(compose)
                .contains(
                        "\n      %s: ${%s:-%s}\n"
                                .formatted(PublicUrl.VARIABLE, PublicUrl.VARIABLE, byItself));
        List<String> examples = examplesOf(compose);
        assertThat(examples).containsExactly("https://postfly.example.com");
        assertThat(compose).contains("another address than " + byItself + ",");
    }

    private static List<String> examplesOf(String text) {
        List<String> examples = new ArrayList<>();
        Matcher example = EXAMPLE.matcher(text);
        while (example.find()) {
            examples.add(example.group(1));
        }
        return examples;
    }

    /** The part of the guide about the public URL. */
    private String section() {
        int start = settings.indexOf("\n## The public URL\n");
        assertThat(start).as("the guide has the section").isNotNegative();
        return settings.substring(start, settings.indexOf("\n## ", start + 1));
    }
}
