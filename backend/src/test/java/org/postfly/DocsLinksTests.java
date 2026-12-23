package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
 *
 * <p>A link to a file of the repository by its address on GitHub, such as the one of a guide to
 * {@code SECURITY.md}, is followed too: the website publishes the guides without the rest of the
 * repository, so a guide links outside {@code docs/} that way.
 */
class DocsLinksTests {

    private static final Path ROOT = Path.of("..");
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");
    private static final Pattern IMAGE = Pattern.compile("\\b(?:src|srcset)=\"([^\"\\s]+)\"");
    private static final String DIAGRAM = ".github/assets/postfly-flow.svg";
    private static final Pattern HEADING = Pattern.compile("^#{1,6} +(.+?) *$");
    private static final Pattern FENCE = Pattern.compile("^ *```");
    private static final String OWNER = "postflyhq";
    private static final Pattern ON_GITHUB =
            Pattern.compile(
                    "^https://github\\.com/([^/]+)/postfly/(?:blob|tree)/main/([^#]+)(?:#(.*))?$");

    @Test
    void linksOfTheGuidesLeadToFilesAndHeadingsThatAreThere() throws IOException {
        List<String> broken = new ArrayList<>();
        List<String> onGitHub = new ArrayList<>();
        int checked = 0;
        for (Path page : pages()) {
            for (String target : linksOf(page)) {
                if (!leadsIntoTheRepository(target)) {
                    // To another site. Nothing that a test should ask for.
                    continue;
                }
                checked++;
                if (ON_GITHUB.matcher(target).matches()) {
                    onGitHub.add(ROOT.relativize(page) + ": " + target);
                }
                problemOf(page, target).ifPresent(broken::add);
            }
        }

        assertThat(broken).isEmpty();
        assertThat(checked).as("the links that were followed").isGreaterThan(40);
        assertThat(onGitHub)
                .as("the links to a file of the repository on GitHub")
                .contains(
                        "docs/security.md:"
                                + " https://github.com/postflyhq/postfly/blob/main/SECURITY.md");
    }

    /** Whether a link leads to a file of the repository, which a test follows. */
    static boolean leadsIntoTheRepository(String target) {
        return ON_GITHUB.matcher(target).matches() || !target.matches("^[a-z][a-z0-9+.-]*:.*");
    }

    /**
     * What is wrong with a link of a page that leads into the repository: a file that is not there,
     * a heading that the file does not have, or the repository of another owner.
     */
    static Optional<String> problemOf(Path page, String target) throws IOException {
        Matcher onGitHub = ON_GITHUB.matcher(target);
        Path to;
        String anchor;
        if (onGitHub.matches()) {
            if (!onGitHub.group(1).equals(OWNER)) {
                return Optional.of(
                        "%s: %s is not in the repository of %s".formatted(page, target, OWNER));
            }
            to = ROOT.resolve(onGitHub.group(2)).normalize();
            anchor = onGitHub.group(3);
        } else {
            int hash = target.indexOf('#');
            String file = hash < 0 ? target : target.substring(0, hash);
            to = file.isEmpty() ? page : page.resolveSibling(file).normalize();
            anchor = hash < 0 ? null : target.substring(hash + 1);
        }
        if (!Files.exists(to)) {
            return Optional.of("%s: %s is not there".formatted(page, target));
        }
        if (anchor != null && !anchorsOf(to).contains(anchor)) {
            return Optional.of("%s: %s names a heading that is not there".formatted(page, target));
        }
        return Optional.empty();
    }

    /** An image that a page shows with HTML, such as the logo at the top of the README. */
    @Test
    void imagesOfTheGuidesAreFilesThatAreThere() throws IOException {
        List<String> missing = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for (Path page : pages()) {
            for (String line : proseOf(page)) {
                Matcher image = IMAGE.matcher(line);
                while (image.find()) {
                    String file = image.group(1);
                    shown.add(ROOT.relativize(page) + ": " + file);
                    if (!Files.isRegularFile(page.resolveSibling(file).normalize())) {
                        missing.add("%s: %s is not there".formatted(page, file));
                    }
                }
            }
        }

        assertThat(missing).isEmpty();
        assertThat(shown)
                .as("the images that were looked for")
                .contains(
                        "README.md: brand/postfly-logo-dark.svg",
                        "README.md: brand/postfly-logo-light.svg",
                        "README.md: " + DIAGRAM,
                        "README.md: .github/assets/screenshot-light.png",
                        "README.md: .github/assets/screenshot-dark.png");
    }

    /**
     * GitHub shows the diagram as an image, and an image is alone: it plays its own animations, and
     * it runs no script and loads no font, style sheet or picture from anywhere else. A diagram
     * that needs one of those would show up broken, or not move.
     */
    @Test
    void diagramOfTheReadmeMovesByItselfAndNeedsNothingFromOutside() throws IOException {
        assumeTrue(
                Files.exists(ROOT.resolve("README.md")), "the README is not next to the backend");
        String readme = Files.readString(ROOT.resolve("README.md"));
        assertThat(readme)
                .as("as an image, with a text for whoever cannot see it")
                .containsPattern(
                        "<img src=\""
                                + Pattern.quote(DIAGRAM)
                                + "\" width=\"880\"\\s+alt=\"[^\"]{40,}\">");
        assertThat(readme).as("not pasted in: GitHub strips it").doesNotContain("<svg");

        String diagram = Files.readString(ROOT.resolve(DIAGRAM));

        assertThat(diagram).startsWith("<svg ").contains("@keyframes");
        assertThat(diagram)
                .doesNotContain("<script")
                .doesNotContain("<foreignObject")
                .doesNotContain("@import")
                .doesNotContainPattern("(?:href|src)=\"(?!#)")
                .doesNotContainPattern("url\\((?!#)");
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

    /** The pages that people read on GitHub: the README files, the guides and their like. */
    private static List<Path> pages() throws IOException {
        assumeTrue(Files.exists(ROOT.resolve("docs")), "the docs are not next to the backend");
        List<Path> pages = new ArrayList<>();
        pages.add(ROOT.resolve("README.md"));
        pages.add(ROOT.resolve("CONTRIBUTING.md"));
        pages.add(ROOT.resolve("SECURITY.md"));
        pages.add(ROOT.resolve("CHANGELOG.md"));
        pages.add(ROOT.resolve("AGENTS.md"));
        pages.add(ROOT.resolve("deploy/loadtest/README.md"));
        try (Stream<Path> docs = Files.list(ROOT.resolve("docs"))) {
            docs.filter(page -> page.toString().endsWith(".md")).sorted().forEach(pages::add);
        }
        return pages;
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
