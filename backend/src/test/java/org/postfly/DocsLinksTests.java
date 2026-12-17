package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The links between the guides lead somewhere: to a file that is there and, if a link names a
 * heading, to a heading that the file has. A heading that is reworded would otherwise leave every
 * link to it pointing at the top of its page.
 */
class DocsLinksTests {

    private static final Path ROOT = Path.of("..");
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");
    private static final Pattern HEADING = Pattern.compile("^#{1,6} +(.+?) *$");
    private static final Pattern FENCE = Pattern.compile("^ *```");

    @Test
    void linksOfTheGuidesLeadToFilesAndHeadingsThatAreThere() throws IOException {
        assumeTrue(Files.exists(ROOT.resolve("docs")), "the docs are not next to the backend");
        List<Path> pages = new ArrayList<>();
        pages.add(ROOT.resolve("README.md"));
        pages.add(ROOT.resolve("AGENTS.md"));
        pages.add(ROOT.resolve("deploy/loadtest/README.md"));
        try (Stream<Path> docs = Files.list(ROOT.resolve("docs"))) {
            docs.filter(page -> page.toString().endsWith(".md")).sorted().forEach(pages::add);
        }

        List<String> broken = new ArrayList<>();
        int checked = 0;
        for (Path page : pages) {
            for (String target : linksOf(page)) {
                if (target.matches("^[a-z][a-z0-9+.-]*:.*")) {
                    // To another site. Nothing that a test should ask for.
                    continue;
                }
                checked++;
                int hash = target.indexOf('#');
                String file = hash < 0 ? target : target.substring(0, hash);
                Path to = file.isEmpty() ? page : page.resolveSibling(file).normalize();
                if (!Files.exists(to)) {
                    broken.add("%s: %s is not there".formatted(page, target));
                } else if (hash >= 0 && !anchorsOf(to).contains(target.substring(hash + 1))) {
                    broken.add("%s: %s names a heading that is not there".formatted(page, target));
                }
            }
        }

        assertThat(broken).isEmpty();
        assertThat(checked).as("the links that were followed").isGreaterThan(40);
    }

    /** What GitHub makes of a heading, for a link to it. */
    @Test
    void anchorOfAHeadingIsWhatGitHubMakesOfIt() {
        assertThat(anchorOf("The headers of the destination"))
                .isEqualTo("the-headers-of-the-destination");
        assertThat(anchorOf("2. The headers of the destination"))
                .isEqualTo("2-the-headers-of-the-destination");
        assertThat(anchorOf("Looking at the body: `path`")).isEqualTo("looking-at-the-body-path");
        assertThat(anchorOf("Retrying 4xx answers")).isEqualTo("retrying-4xx-answers");
        assertThat(anchorOf("What waits and what failed")).isEqualTo("what-waits-and-what-failed");
    }

    private static List<String> linksOf(Path page) throws IOException {
        List<String> links = new ArrayList<>();
        for (String line : proseOf(page)) {
            Matcher link = LINK.matcher(line);
            while (link.find()) {
                links.add(link.group(1));
            }
        }
        return links;
    }

    private static Set<String> anchorsOf(Path page) throws IOException {
        Set<String> anchors = new TreeSet<>();
        for (String line : proseOf(page)) {
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                anchors.add(anchorOf(heading.group(1)));
            }
        }
        return anchors;
    }

    /** The lines of a page that are not in a code block. */
    private static List<String> proseOf(Path page) throws IOException {
        List<String> prose = new ArrayList<>();
        boolean inACodeBlock = false;
        for (String line : Files.readAllLines(page)) {
            if (FENCE.matcher(line).find()) {
                inACodeBlock = !inACodeBlock;
            } else if (!inACodeBlock) {
                prose.add(line);
            }
        }
        return prose;
    }

    private static String anchorOf(String heading) {
        return heading.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N} _-]", "")
                .replace(' ', '-');
    }
}
