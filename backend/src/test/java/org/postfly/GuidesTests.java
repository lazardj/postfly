package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Every guide in {@code docs/} starts with its title and a description, for the site that publishes
 * the guides, and then with its heading, for whoever reads it on GitHub. The heading is the title.
 */
class GuidesTests {

    private static final Path DOCS = Path.of("..", "docs");
    private static final Path README = Path.of("..", "README.md");

    /** About as much as a search engine shows of a page. */
    private static final int LONGEST_DESCRIPTION = 160;

    @Test
    void everyGuideStartsWithItsTitleAndADescription() throws IOException {
        List<String> titles = new ArrayList<>();
        for (Path guide : guides()) {
            String text = Files.readString(guide);
            String name = guide.getFileName().toString();
            assertThat(text).as(name).startsWith("---\n");
            int end = text.indexOf("\n---\n", 3);
            assertThat(end).as("%s has an end of its front matter", name).isPositive();

            Map<String, Object> front = yaml(text.substring(4, end));

            assertThat(front).as(name).containsOnlyKeys("title", "description");
            assertThat(front.values()).as(name).allMatch(String.class::isInstance);
            String title = (String) front.get("title");
            String description = (String) front.get("description");
            assertThat(text.substring(end + 5)).as(name).startsWith("\n# " + title + "\n");
            assertThat(description)
                    .as("the description of %s", name)
                    .endsWith(".")
                    .hasSizeLessThanOrEqualTo(LONGEST_DESCRIPTION);
            titles.add(title);
        }

        assertThat(titles).as("a title for each guide").doesNotHaveDuplicates();
        assertThat(titles)
                .contains(
                        "Quickstart",
                        "Configuration",
                        "Providers",
                        "Security",
                        "Backup and upgrade");
    }

    /** The README lists every guide in its table, by its title, with what it is about. */
    @Test
    void readmeListsEveryGuideByItsTitle() throws IOException {
        String readme = Files.readString(README);
        List<String> listed = new ArrayList<>();
        for (Path guide : guides()) {
            String text = Files.readString(guide);
            String title =
                    (String) yaml(text.substring(4, text.indexOf("\n---\n", 3))).get("title");
            String name = guide.getFileName().toString();

            assertThat(readme)
                    .as("the README lists %s", name)
                    .containsPattern(
                            "\n\\| \\["
                                    + Pattern.quote(title)
                                    + "\\]\\(docs/"
                                    + Pattern.quote(name)
                                    + "\\) +\\| [^|\n]+\\. +\\|\n");
            listed.add(name);
        }

        assertThat(readme.split("\\]\\(docs/[\\w-]+\\.md\\) +\\|", -1))
                .as("a row for each guide, and no other")
                .hasSize(listed.size() + 1);
    }

    private static List<Path> guides() throws IOException {
        assumeTrue(Files.exists(DOCS), "the docs are not next to the backend");
        try (Stream<Path> docs = Files.list(DOCS)) {
            return docs.filter(page -> page.toString().endsWith(".md")).sorted().toList();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> yaml(String text) {
        Object read = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        assertThat(read).as("front matter with fields").isInstanceOf(Map.class);
        return (Map<String, Object>) read;
    }
}
