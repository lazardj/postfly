package org.postfly;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The workflow that publishes a release when a tag such as {@code v0.1.0} is pushed.
 *
 * <p>Nothing of a release is published before every check of CI has passed, and the tag {@code
 * latest}, which {@code deploy/compose.yml} starts, goes to the image only once the image has
 * passed the quickstart on both of its platforms. These tests hold the workflow to that, since it
 * runs for the first time when it publishes.
 */
class ReleaseWorkflowTests {

    private static final Path ROOT = Path.of("..");
    private static final Path RELEASE = ROOT.resolve(".github/workflows/release.yml");
    private static final Path CI = ROOT.resolve(".github/workflows/ci.yml");
    private static final Path NOTES = ROOT.resolve(".github/scripts/release-notes.sh");
    private static final Path CHANGELOG = ROOT.resolve("CHANGELOG.md");
    private static final Pattern SECTION =
            Pattern.compile("## \\[(\\d+\\.\\d+\\.\\d+)\\] - (\\d{4}-\\d{2}-\\d{2})");

    private static Map<String, Object> workflow;
    private static Map<String, Object> jobs;

    @BeforeAll
    static void readTheWorkflow() throws IOException {
        // The tests run in a checkout of the repository, and there the files have to be there.
        assumeTrue(Files.exists(ROOT.resolve("README.md")), "the backend is not in a checkout");
        workflow = yaml(Files.readString(RELEASE));
        jobs = map(workflow.get("jobs"));
    }

    @Test
    void releaseIsMadeFromATagThatNamesAVersionWithNotes() {
        assertThat(map(triggers(workflow).get("push"))).isEqualTo(Map.of("tags", List.of("v*")));
        String read = run(job("prepare"), "Read the release from its tag");

        assertThat(read)
                .contains("version=${GITHUB_REF_NAME#v}")
                .contains("[[ $version =~ ^[0-9]+\\.[0-9]+\\.[0-9]+$ ]]")
                .contains(".github/scripts/release-notes.sh \"$version\"");
        assertThat(map(workflow.get("concurrency")))
                .as("no release is cut off halfway")
                .containsEntry("cancel-in-progress", false);
    }

    /** GHCR takes lowercase names only, and the Compose file starts the image of the owner. */
    @Test
    void imageIsNamedForTheOwnerOfTheRepositoryInLowercase() throws IOException {
        String read = run(job("prepare"), "Read the release from its tag");
        Map<String, Object> compose = yaml(Files.readString(ROOT.resolve("deploy/compose.yml")));
        Object started = map(map(map(compose.get("services")).get("postfly"))).get("image");

        assertThat(read).contains("echo \"image=ghcr.io/${GITHUB_REPOSITORY_OWNER,,}/postfly\"");
        assertThat(started).isEqualTo("ghcr.io/postflyhq/postfly:latest");
    }

    @Test
    void everyCheckOfCiPassesBeforeAnythingIsBuilt() throws IOException {
        Map<String, Object> ci = yaml(Files.readString(CI));

        assertThat(job("checks")).containsEntry("uses", "./.github/workflows/ci.yml");
        assertThat(triggers(ci)).containsKey("workflow_call");
        assertThat(list(job("image").get("needs"))).contains("checks");
    }

    @Test
    void imageIsPushedForBothPlatformsWithTheVersionOfTheTag() {
        Map<String, Object> image = job("image");
        Map<String, Object> build = with(step(image, "docker/build-push-action@"));
        Map<String, Object> meta = step(image, "docker/metadata-action@");

        assertThat(build)
                .containsEntry("platforms", "linux/amd64,linux/arm64")
                .containsEntry("build-args", "VERSION=${{ env.VERSION }}")
                .containsEntry("push", true)
                .containsEntry("tags", "${{ steps.meta.outputs.tags }}")
                .containsEntry("labels", "${{ steps.meta.outputs.labels }}")
                .containsEntry("annotations", "${{ steps.meta.outputs.annotations }}");
        assertThat(with(meta))
                .containsEntry("tags", "type=semver,pattern={{version}}")
                .as("latest waits for the quickstart")
                .containsEntry("flavor", "latest=false");
        assertThat(map(meta.get("env")))
                .as("the index has the annotations too, by which GHCR links the package")
                .containsEntry("DOCKER_METADATA_ANNOTATIONS_LEVELS", "manifest,index");
        assertThat(run(image, "Check that the image says where it comes from"))
                .contains("org.opencontainers.image.source")
                .contains("$GITHUB_SERVER_URL/$GITHUB_REPOSITORY");
    }

    /** The image build takes the Maven downloads from the cache of the builder that it uses. */
    @Test
    void mavenDownloadsGoToTheBuilderThatBuildsTheImage() {
        List<String> steps = new ArrayList<>();
        for (Object step : list(job("image").get("steps"))) {
            Object uses = map(step).get("uses");
            steps.add(uses == null ? "" : uses.toString());
        }
        int builder = indexOf(steps, "docker/setup-buildx-action@");
        int downloads = steps.indexOf("./.github/actions/maven-downloads");
        int build = indexOf(steps, "docker/build-push-action@");

        assertThat(builder).isNotNegative();
        assertThat(downloads).isGreaterThan(builder);
        assertThat(build).isGreaterThan(downloads);
    }

    @Test
    void imageGetsLatestOnlyAfterTheQuickstartOnBothPlatforms() throws IOException {
        Map<String, Object> quickstart = job("quickstart");
        Map<String, Object> publish = job("publish");
        String start = run(quickstart, "Start the Compose file with the image of the release");

        assertThat(map(map(quickstart.get("strategy")).get("matrix")).get("runner"))
                .isEqualTo(List.of("ubuntu-24.04", "ubuntu-24.04-arm"));
        assertThat(start)
                .contains("cp deploy/compose.yml \"$folder/compose.yml\"")
                .contains("\"$IMAGE:$VERSION\"")
                .doesNotContain(".env");
        assertThat(run(quickstart, "Receive and deliver a webhook"))
                .isEqualTo("EXPECTED_VERSION=\"$VERSION\" deploy/quickstart-test.sh");
        assertThat(list(publish.get("needs"))).contains("quickstart");
        assertThat(run(publish, "Make the release the image that the Compose file starts"))
                .isEqualTo(
                        "docker buildx imagetools create --tag \"$IMAGE:latest\""
                                + " \"$IMAGE:$VERSION\"");
        assertThat(Files.readString(RELEASE).split(":latest", -1))
                .as("nothing else names the tag latest")
                .hasSize(2);
    }

    @Test
    void onlyTheJobsThatPublishMayWrite() {
        assertThat(map(workflow.get("permissions"))).isEqualTo(Map.of("contents", "read"));
        assertThat(map(job("image").get("permissions")))
                .isEqualTo(Map.of("contents", "read", "packages", "write"));
        assertThat(map(job("quickstart").get("permissions")))
                .isEqualTo(Map.of("contents", "read", "packages", "read"));
        assertThat(map(job("publish").get("permissions")))
                .isEqualTo(Map.of("contents", "write", "packages", "write"));
        assertThat(job("prepare")).doesNotContainKey("permissions");
        assertThat(job("checks")).doesNotContainKey("permissions");
    }

    /** The registry is reached with the token of the workflow, and with no secret of its own. */
    @Test
    void registryIsReachedWithTheTokenOfTheWorkflow() throws IOException {
        for (String name : List.of("image", "quickstart", "publish")) {
            Map<String, Object> login = with(step(job(name), "docker/login-action@"));

            assertThat(login)
                    .as(name)
                    .isEqualTo(
                            Map.of(
                                    "registry", "ghcr.io",
                                    "username", "${{ github.actor }}",
                                    "password", "${{ secrets.GITHUB_TOKEN }}"));
        }
        assertThat(Files.readString(RELEASE).replace("secrets.GITHUB_TOKEN", ""))
                .doesNotContain("secrets.");
    }

    @Test
    void releaseNotesAreTheSectionOfTheVersion(@TempDir Path folder)
            throws IOException, InterruptedException {
        Path changelog = folder.resolve("CHANGELOG.md");
        Files.writeString(
                changelog,
                """
                # Changelog

                ## [0.2.0] - 2027-02-01

                - Something new.

                ## [0.1.0] - 2026-12-23

                The first release.

                - Webhooks come in.

                ## [0.1.0-rc] - 2026-12-20

                - Not this.
                """);

        assertThat(notes("0.1.0", changelog))
                .isEqualTo(new Result(0, "The first release.\n\n- Webhooks come in.\n"));
        assertThat(notes("0.2.0", changelog)).isEqualTo(new Result(0, "- Something new.\n"));
        assertThat(notes("0.1", changelog).status()).isEqualTo(1);
        assertThat(notes("0.3.0", changelog).status()).isEqualTo(1);
    }

    @Test
    void releaseWithoutNotesIsRefused(@TempDir Path folder)
            throws IOException, InterruptedException {
        Path changelog = folder.resolve("CHANGELOG.md");
        Files.writeString(
                changelog, "# Changelog\n\n## [0.1.0] - 2026-12-23\n\n\n## [0.0.1]\n\n- Old.\n");

        Result result = notes("0.1.0", changelog);

        assertThat(result.status()).isEqualTo(1);
        assertThat(result.output()).contains("has no notes for 0.1.0");
    }

    /**
     * A tag finds the notes of its release, from the first one on: every section of the changelog
     * is a release with its version and its day, the newest first, and has notes.
     */
    @Test
    void changelogHasNotesForEveryReleaseThatItNames() throws IOException, InterruptedException {
        List<String> versions = new ArrayList<>();
        Version before = null;
        LocalDate dayBefore = LocalDate.MIN;
        // From the bottom up: the oldest release first.
        for (String line : Files.readAllLines(CHANGELOG).reversed()) {
            if (!line.startsWith("## ")) {
                continue;
            }
            Matcher release = SECTION.matcher(line);
            assertThat(release.matches()).as("a release and its day: %s", line).isTrue();
            Version version = Version.parse(release.group(1));
            LocalDate day = LocalDate.parse(release.group(2));
            assertThat(before == null || version.compareTo(before) > 0)
                    .as("%s is newer than the release below it", line)
                    .isTrue();
            assertThat(day).as("the day of %s", line).isAfterOrEqualTo(dayBefore);
            before = version;
            dayBefore = day;
            versions.add(release.group(1));

            Result notes = notes(release.group(1), CHANGELOG);
            assertThat(notes.status()).as("the notes of %s: %s", line, notes.output()).isZero();
        }

        assertThat(versions).as("the releases, the oldest first").startsWith("0.1.0");
    }

    // Helpers

    private record Result(int status, String output) {}

    /** What the script of the workflow prints for the version, and how it ends. */
    private static Result notes(String version, Path changelog)
            throws IOException, InterruptedException {
        Process process =
                new ProcessBuilder("bash", NOTES.toString(), version, changelog.toString())
                        .redirectErrorStream(true)
                        .start();
        String output = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the script ends").isTrue();
        return new Result(process.exitValue(), output);
    }

    /** What starts a workflow. YAML 1.1 reads the key {@code on} as {@code true}. */
    private static Map<String, Object> triggers(Map<String, Object> workflow) {
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) workflow).entrySet()) {
            if (Boolean.TRUE.equals(entry.getKey()) || "on".equals(entry.getKey())) {
                return map(entry.getValue());
            }
        }
        throw new AssertionError("The workflow says nothing about what starts it");
    }

    private static Map<String, Object> job(String name) {
        assertThat(jobs).containsKey(name);
        return map(jobs.get(name));
    }

    /** The first step of the job that uses the action, such as {@code docker/login-action@}. */
    private static Map<String, Object> step(Map<String, Object> job, String action) {
        for (Object step : list(job.get("steps"))) {
            Object uses = map(step).get("uses");
            if (uses != null && uses.toString().startsWith(action)) {
                return map(step);
            }
        }
        throw new AssertionError("No step uses " + action);
    }

    /** What the step of the job with that name runs. */
    private static String run(Map<String, Object> job, String name) {
        for (Object step : list(job.get("steps"))) {
            if (name.equals(map(step).get("name"))) {
                return map(step).get("run").toString().strip();
            }
        }
        throw new AssertionError("No step is named " + name);
    }

    private static Map<String, Object> with(Map<String, Object> step) {
        return map(step.get("with"));
    }

    private static int indexOf(List<String> uses, String action) {
        for (int i = 0; i < uses.size(); i++) {
            if (uses.get(i).startsWith(action)) {
                return i;
            }
        }
        return -1;
    }

    private static Map<String, Object> yaml(String text) {
        return map(new Yaml(new SafeConstructor(new LoaderOptions())).load(text));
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
