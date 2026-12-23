package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The forms that a new issue starts with, and the chooser that offers them, in {@code
 * .github/ISSUE_TEMPLATE}. GitHub reads them only when somebody opens an issue, and leaves a form
 * out of the chooser when it cannot read it. These tests hold them to GitHub's schema of a form:
 * the keys that it knows, a field id of its own for everything that is asked, and links that lead
 * to files of the repository.
 */
class IssueTemplatesTests {

    private static final Path ROOT = Path.of("..");
    private static final Path TEMPLATES = ROOT.resolve(".github/ISSUE_TEMPLATE");
    private static final Path CHOOSER = TEMPLATES.resolve("config.yml");
    private static final String SECURITY =
            "https://github.com/postflyhq/postfly/blob/main/SECURITY.md";

    private static final Set<String> FORM =
            Set.of(
                    "name",
                    "description",
                    "title",
                    "labels",
                    "assignees",
                    "projects",
                    "type",
                    "body");
    private static final Set<String> ELEMENT = Set.of("type", "id", "attributes", "validations");

    /** The attributes of each type of field, and what can be asked of its value. */
    private static final Map<String, Set<String>> ATTRIBUTES =
            Map.of(
                    "markdown", Set.of("value"),
                    "input", Set.of("label", "description", "placeholder", "value"),
                    "textarea", Set.of("label", "description", "placeholder", "value", "render"),
                    "dropdown", Set.of("label", "description", "multiple", "options", "default"),
                    "checkboxes", Set.of("label", "description", "options"),
                    "upload", Set.of("label", "description"));

    private static final Map<String, Set<String>> VALIDATIONS =
            Map.of(
                    "markdown", Set.of(),
                    "input", Set.of("required", "min_length"),
                    "textarea", Set.of("required", "min_length"),
                    "dropdown", Set.of("required"),
                    "checkboxes", Set.of("required"),
                    "upload", Set.of("required", "accept"));

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern LINK = Pattern.compile("\\]\\(([^)\\s]+)\\)");

    @Test
    void formsHaveWhatGitHubReadsAndNothingElse() throws IOException {
        Set<String> names = new HashSet<>();
        List<Path> forms = forms();
        assertThat(forms)
                .extracting(form -> form.getFileName().toString())
                .containsExactly("bug-report.yml", "feature-request.yml");

        for (Path form : forms) {
            Map<String, Object> fields = yaml(form);
            assertThat(fields.keySet()).as("%s", form).isSubsetOf(FORM);
            String name = text(fields.get("name"));
            assertThat(name).as("the name of %s, in the chooser", form).hasSizeGreaterThan(3);
            assertThat(names.add(name)).as("%s has a name of its own", form).isTrue();
            assertThat(text(fields.get("description"))).as("%s", form).isNotBlank();

            Set<String> ids = new HashSet<>();
            boolean asksForSomething = false;
            for (Object element : list(fields.get("body"))) {
                Map<String, Object> field = map(element);
                String type = text(field.get("type"));
                assertThat(ATTRIBUTES).as("%s: the type %s", form, type).containsKey(type);
                assertThat(field.keySet()).as("%s: a field", form).isSubsetOf(ELEMENT);
                Map<String, Object> attributes = map(field.get("attributes"));
                assertThat(attributes.keySet())
                        .as("%s: the attributes of a field of the type %s", form, type)
                        .isSubsetOf(ATTRIBUTES.get(type));
                if (field.containsKey("validations")) {
                    Map<String, Object> validations = map(field.get("validations"));
                    assertThat(validations.keySet())
                            .as("%s: what a field of the type %s is checked for", form, type)
                            .isSubsetOf(VALIDATIONS.get(type));
                    if (validations.containsKey("required")) {
                        assertThat(validations.get("required")).isInstanceOf(Boolean.class);
                    }
                }

                if (type.equals("markdown")) {
                    assertThat(field)
                            .as("%s: a text, which asks nothing", form)
                            .doesNotContainKey("id");
                    assertThat(text(attributes.get("value"))).isNotBlank();
                    continue;
                }
                asksForSomething = true;
                String id = text(field.get("id"));
                assertThat(id).as("%s: the id of a field", form).matches(ID);
                assertThat(ids.add(id)).as("%s: the id %s is there once", form, id).isTrue();
                assertThat(text(attributes.get("label"))).as("%s: %s", form, id).isNotBlank();
                if (attributes.containsKey("options") && type.equals("dropdown")) {
                    // YAML reads an option such as yes or 1 as something else than a text.
                    assertThat(list(attributes.get("options")))
                            .as("%s: the options of %s", form, id)
                            .isNotEmpty()
                            .doesNotHaveDuplicates()
                            .allMatch(String.class::isInstance);
                }
            }
            assertThat(asksForSomething).as("%s asks for something", form).isTrue();
        }
    }

    @Test
    void issueStartsWithAFormAndAVulnerabilityIsNoIssue() throws IOException {
        Map<String, Object> chooser = yaml(CHOOSER);

        assertThat(chooser).containsOnlyKeys("blank_issues_enabled", "contact_links");
        assertThat(chooser.get("blank_issues_enabled")).isEqualTo(false);
        List<Object> links = list(chooser.get("contact_links"));
        for (Object link : links) {
            assertThat(map(link)).containsOnlyKeys("name", "url", "about");
            assertThat(map(link).values()).allMatch(value -> !text(value).isBlank());
        }
        assertThat(map(links.getFirst()))
                .as("first, where a vulnerability goes")
                .containsEntry("name", "Report a vulnerability")
                .containsEntry("url", SECURITY);
    }

    /** A form does not show the version: the web UI does, where the form says it does. */
    @Test
    void bugReportFindsTheVersionWhereTheWebUiShowsIt() throws IOException {
        Path web = ROOT.resolve("apps/web");
        assumeTrue(Files.exists(web), "the web app is not next to the backend");
        Map<String, Object> version = fieldOf(yaml(TEMPLATES.resolve("bug-report.yml")), "version");

        assertThat(text(map(version.get("attributes")).get("description")))
                .contains("the page Settings shows under This instance");
        assertThat(Files.readString(web.resolve("lib/navigation.ts")))
                .contains("{ title: \"Settings\", href: \"/settings\"");
        assertThat(Files.readString(web.resolve("app/(app)/settings/page.tsx")))
                .contains("<Section title=\"This instance\">");
        assertThat(Files.readString(web.resolve("components/settings/instance-facts.tsx")))
                .contains("<Fact name=\"Version\">");
    }

    /**
     * An issue is read at an address of its own, where a relative link leads nowhere: a template
     * links to a file of the repository by its address on GitHub.
     */
    @Test
    void linksOfTheTemplatesLeadToFilesThatAreThere() throws IOException {
        List<String> followed = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        List<Path> templates = new ArrayList<>(forms());
        templates.add(CHOOSER);
        for (Path template : templates) {
            for (String text : textsOf(yaml(template))) {
                List<String> targets = new ArrayList<>();
                Matcher link = LINK.matcher(text);
                while (link.find()) {
                    targets.add(link.group(1));
                }
                if (text.startsWith("https://")) {
                    targets.add(text);
                }
                for (String target : targets) {
                    if (!target.startsWith("https://")) {
                        broken.add("%s: %s is relative".formatted(template, target));
                    } else if (DocsLinksTests.leadsIntoTheRepository(target)) {
                        followed.add(ROOT.relativize(template) + ": " + target);
                        DocsLinksTests.problemOf(template, target).ifPresent(broken::add);
                    }
                }
            }
        }

        assertThat(broken).isEmpty();
        assertThat(followed)
                .contains(
                        ".github/ISSUE_TEMPLATE/config.yml: " + SECURITY,
                        ".github/ISSUE_TEMPLATE/bug-report.yml: " + SECURITY,
                        ".github/ISSUE_TEMPLATE/feature-request.yml: "
                                + "https://github.com/postflyhq/postfly/blob/main/AGENTS.md"
                                + "#out-of-scope-for-v01");
    }

    // Helpers

    /** The forms, without the chooser. */
    private static List<Path> forms() throws IOException {
        assumeTrue(Files.exists(TEMPLATES), "the templates are not next to the backend");
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            return files.filter(file -> file.toString().endsWith(".yml"))
                    .filter(file -> !file.equals(CHOOSER))
                    .sorted()
                    .toList();
        }
    }

    private static Map<String, Object> fieldOf(Map<String, Object> form, String id) {
        for (Object element : list(form.get("body"))) {
            if (id.equals(map(element).get("id"))) {
                return map(element);
            }
        }
        throw new AssertionError("The form has no field " + id);
    }

    /** Every text in a file, at any depth. */
    private static List<String> textsOf(Object node) {
        List<String> texts = new ArrayList<>();
        switch (node) {
            case String text -> texts.add(text);
            case Map<?, ?> fields -> fields.values().forEach(value -> texts.addAll(textsOf(value)));
            case List<?> items -> items.forEach(item -> texts.addAll(textsOf(item)));
            default -> {}
        }
        return texts;
    }

    private static Map<String, Object> yaml(Path file) throws IOException {
        return map(new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file)));
    }

    private static String text(Object node) {
        assertThat(node).as("a text").isInstanceOf(String.class);
        return (String) node;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object node) {
        assertThat(node).as("a part of the file that has fields").isInstanceOf(Map.class);
        return (Map<String, Object>) node;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object node) {
        assertThat(node).as("a part of the file that is a list").isInstanceOf(List.class);
        return (List<Object>) node;
    }
}
