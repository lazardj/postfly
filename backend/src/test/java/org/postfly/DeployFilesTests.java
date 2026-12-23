package org.postfly;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The files that start Postfly with Docker: the Compose files, the Dockerfile, and what the guides
 * and CI say about them.
 *
 * <p>People download {@code deploy/compose.yml} by itself and start it. So it needs nothing: no
 * setting, no other file and no build. What Postfly keeps outside the database, its encryption key,
 * is in a volume that the image and the Compose file agree about.
 */
class DeployFilesTests {

    private static final Path ROOT = Path.of("..");
    private static final Path COMPOSE = ROOT.resolve("deploy/compose.yml");
    private static final Path BUILD = ROOT.resolve("deploy/compose.build.yml");
    private static final Path LOAD_TEST = ROOT.resolve("deploy/loadtest/compose.yml");
    private static final Path LOAD_TEST_SCRIPT = ROOT.resolve("deploy/loadtest/run.sh");
    private static final Path DOCKERFILE = ROOT.resolve("Dockerfile");
    private static final Path CI = ROOT.resolve(".github/workflows/ci.yml");
    private static final Path GUIDE = ROOT.resolve("docs/configuration.md");
    private static final Path QUICKSTART = ROOT.resolve("docs/quickstart.md");
    private static final Path SECURITY = ROOT.resolve("docs/security.md");
    private static final Path BACKUP = ROOT.resolve("docs/backup-and-upgrade.md");
    private static final Path README = ROOT.resolve("README.md");
    private static final Path CONTRIBUTING = ROOT.resolve("CONTRIBUTING.md");
    private static final Pattern SHELL_WORD = Pattern.compile("'([^']*)'|(\\S+)");

    /** A file that a command gives to Compose: {@code -f deploy/compose.yml}. */
    private static final Pattern FILE_OPTION =
            Pattern.compile("(?:\\s-f|\\s--file)[ =]([\\w./-]+\\.ya?ml)");

    private static String composeText;
    private static Map<String, Object> compose;
    private static Map<String, Object> postgres;
    private static Map<String, Object> postfly;
    private static String dockerfile;

    @BeforeAll
    static void readTheFiles() throws IOException {
        // The tests run in a checkout of the repository, and there the files have to be there.
        assumeTrue(Files.exists(ROOT.resolve("README.md")), "the backend is not in a checkout");
        composeText = Files.readString(COMPOSE);
        compose = yaml(composeText);
        postgres = map(map(compose.get("services")).get("postgres"));
        postfly = map(map(compose.get("services")).get("postfly"));
        dockerfile = Files.readString(DOCKERFILE);
    }

    /** Compose stops at a variable that has to be set, and puts nothing where one is not set. */
    @Test
    void composeFileAsksForNoSetting() {
        List<String> seen = new ArrayList<>();
        List<String> withoutADefault = new ArrayList<>();
        Matcher variable =
                Pattern.compile("\\$(?:\\$|\\{[^}\\n]*}?|\\w*)")
                        .matcher(withoutComments(composeText));
        while (variable.find()) {
            String found = variable.group();
            seen.add(found);
            if (!found.equals("$$") && !found.matches("\\$\\{[A-Z][A-Z0-9_]*:?-[^}]*}")) {
                withoutADefault.add(found);
            }
        }

        assertThat(withoutADefault).isEmpty();
        assertThat(seen)
                .as("the variables that were looked at")
                .contains("${POSTFLY_DATABASE_PASSWORD:-postfly}");
    }

    @Test
    void composeFileNeedsNoFileBesideItself() {
        assertThat(compose).containsOnlyKeys("name", "services", "volumes");
        assertThat(map(compose.get("services"))).containsOnlyKeys("postgres", "postfly");
        Map<String, Object> volumes = map(compose.get("volumes"));

        for (Map<String, Object> service : List.of(postgres, postfly)) {
            assertThat(service)
                    .as("an image to pull, nothing to build and nothing of another file")
                    .containsKey("image")
                    .doesNotContainKeys("build", "extends", "configs", "secrets");
            for (Object mounted : list(service.get("volumes"))) {
                String source = ((String) mounted).substring(0, ((String) mounted).indexOf(':'));
                assertThat(volumes).as("a volume, not a folder of the host").containsKey(source);
            }
        }
        assertThat(volumes.values()).as("volumes that Compose makes").containsOnlyNulls();
        assertThat(postgres).doesNotContainKey("env_file");
        assertThat(list(postfly.get("env_file")))
                .as("the file with the settings is next to the Compose file, and may be missing")
                .containsExactly(Map.of("path", ".env", "required", false));
    }

    @Test
    void composeFileStartsTheReleasedImage() throws IOException {
        Matcher repository =
                Pattern.compile(
                                "https://raw\\.githubusercontent\\.com/([\\w-]+)/postfly/main/"
                                        + "deploy/compose\\.yml")
                        .matcher(Files.readString(README));
        assertThat(repository.find()).as("the README says where the Compose file is").isTrue();
        assertThat(Files.readString(CONTRIBUTING))
                .contains("git clone https://github.com/" + repository.group(1) + "/postfly.git");

        assertThat(postfly.get("image"))
                .isEqualTo("ghcr.io/" + repository.group(1) + "/postfly:latest");
        assertThat(composeText)
                .as("the Compose file says where the guide to the settings is")
                .contains("https://github.com/" + repository.group(1) + "/postfly.");
        assertThat(postgres.get("image")).isEqualTo("postgres:18");
        assertThat(Files.readString(GUIDE)).contains("Postfly needs PostgreSQL 18 or newer.");
    }

    /**
     * A name that Postfly does not read would look like a setting and do nothing. The key is not
     * set here: Postfly makes one, and a key in this file would be the same for everybody.
     */
    @Test
    void settingsOfTheComposeFileAreOnesThatPostflyReads() throws IOException {
        String settings = new ClassPathResource("application.yml").getContentAsString(UTF_8);
        String guide = Files.readString(GUIDE);
        Map<String, Object> given = map(postfly.get("environment"));

        assertThat(given).isNotEmpty();
        for (String name : given.keySet()) {
            assertThat(settings).as("application.yml reads " + name).contains("${" + name + ":");
            assertThat(guide).as("the guide lists " + name).contains("\n| `" + name + "` | ");
        }
        assertThat(given).doesNotContainKeys("POSTFLY_ENCRYPTION_KEY", "POSTFLY_DATA_DIR");
        assertThat(withoutComments(composeText)).doesNotContain("ENCRYPTION_KEY");
    }

    @Test
    void postflyIsGivenTheDatabaseThatTheComposeFileStarts() {
        Map<String, Object> database = map(postgres.get("environment"));
        Map<String, Object> given = map(postfly.get("environment"));

        assertThat(given.get("POSTFLY_DATABASE_URL"))
                .isEqualTo("jdbc:postgresql://postgres:5432/" + database.get("POSTGRES_DB"));
        assertThat(given.get("POSTFLY_DATABASE_USERNAME")).isEqualTo(database.get("POSTGRES_USER"));
        assertThat(given.get("POSTFLY_DATABASE_PASSWORD"))
                .as("one password, set in one place")
                .isEqualTo(database.get("POSTGRES_PASSWORD"))
                .isEqualTo("${POSTFLY_DATABASE_PASSWORD:-postfly}");
        assertThat(map(map(postfly.get("depends_on")).get("postgres")))
                .as("Postfly starts when the database answers")
                .containsEntry("condition", "service_healthy");
        assertThat(postgres).containsKey("healthcheck");
    }

    /** Docker calls Postfly healthy when it can take requests, which its readiness says. */
    @Test
    void composeFileChecksWhetherPostflyIsReady() {
        assertThat(list(map(postfly.get("healthcheck")).get("test")))
                .containsExactly(
                        "CMD",
                        "wget",
                        "-q",
                        "-O",
                        "/dev/null",
                        "http://127.0.0.1:8080/actuator/health/readiness");
    }

    /** The password of the database is one that everybody knows, unless it is set. */
    @Test
    void databaseIsReachableFromThePostflyContainerOnly() {
        assertThat(postgres).doesNotContainKeys("ports", "network_mode");
        assertThat(list(postfly.get("ports"))).containsExactly("8080:8080");
        assertThat(runtimeStage()).contains("\nEXPOSE 8080\n");
    }

    @Test
    void imageHasItsDataFolderWhereTheComposeFileMountsAVolume() {
        String runtime = runtimeStage();
        Matcher folder = Pattern.compile("\nENV POSTFLY_DATA_DIR=(\\S+)\n").matcher(runtime);
        assertThat(folder.find()).as("the image says where its data folder is").isTrue();
        String dataDir = folder.group(1);

        assertThat(dataDir).isEqualTo("/data");
        assertThat(list(postfly.get("volumes")))
                .as("a volume with a name, so that the next containers find the key again")
                .containsExactly("postfly-data:" + dataDir);
        assertThat(list(postgres.get("volumes"))).containsExactly("pgdata:/var/lib/postgresql");
    }

    /** A volume that is mounted for the first time gets the owner and the mode of the folder. */
    @Test
    void dataFolderOfTheImageBelongsToTheUserThatPostflyRunsAs() {
        String runtime = runtimeStage();
        int user = runtime.indexOf("\nRUN addgroup -S -g 10001 postfly && adduser -S -u 10001 ");
        int folder =
                runtime.indexOf(
                        "\nRUN mkdir /data && chown postfly:postfly /data && chmod 700 /data\n");
        int runsAs = runtime.indexOf("\nUSER 10001:10001\n");

        assertThat(user).as("the user is made").isPositive();
        assertThat(folder).as("the folder is made for that user").isGreaterThan(user);
        assertThat(runsAs).as("and only then the image gives up root").isGreaterThan(folder);
    }

    /**
     * With {@code VOLUME}, a container that mounts nothing gets a volume without a name. The key in
     * it is as good as lost, and nothing says so.
     */
    @Test
    void imageDeclaresNoVolume() {
        assertThat(dockerfile.lines().map(line -> line.strip().toUpperCase(Locale.ROOT)))
                .isNotEmpty()
                .noneMatch(line -> line.startsWith("VOLUME"));
    }

    /**
     * A release is built for amd64 and arm64. Its jar and its web UI are the same for both, so they
     * are built once, on the platform of the machine that builds, and not again in an emulator,
     * where a build of the backend takes many times as long. The last stage, what the image is, is
     * made for each platform.
     */
    @Test
    void onlyTheLastStageIsMadeForEachPlatform() {
        List<String> stages = dockerfile.lines().filter(line -> line.startsWith("FROM ")).toList();

        assertThat(stages).hasSize(3);
        assertThat(stages.subList(0, stages.size() - 1))
                .allMatch(stage -> stage.startsWith("FROM --platform=$BUILDPLATFORM "));
        assertThat(stages.getLast()).doesNotContain("--platform");
    }

    /** What Postfly says its version is, as {@code postfly.version}: what a release gives. */
    @Test
    void buildGivesTheVersionOfAReleaseToMaven() throws IOException {
        assertThat(Files.readString(Path.of("pom.xml")))
                .contains("\n    <version>${revision}</version>\n")
                .containsPattern("\n        <revision>\\d+\\.\\d+\\.\\d+-SNAPSHOT</revision>\n");
        assertThat(Files.readString(Path.of("src/main/resources/application.yml")))
                .contains("\n  version: \"@project.version@\"\n");
        assertThat(dockerfile)
                .contains("\nARG VERSION\n")
                .contains(" ${VERSION:+-Drevision=$VERSION} package\n");
    }

    @Test
    void guidesNameTheVolumeTheFolderAndTheUserOfTheImage() throws IOException {
        String guide = inOneLine(Files.readString(GUIDE));
        String readme = inOneLine(Files.readString(ROOT.resolve("README.md")));

        assertThat(guide)
                .contains("| `POSTFLY_DATA_DIR` | `./data`, and `/data` in the image | ")
                .contains("The image has its data folder at `/data`, and the Compose file in")
                .contains("mounts the volume `postfly-data` there.")
                .contains("it runs as the user with the id `10001`.")
                .contains("has a volume at `/data`");
        assertThat(readme).contains("keeps it in the volume `postfly-data`.");
        assertThat(composeText).contains("keeps it in\n# the volume postfly-data.");
    }

    /** What is built here must never be taken for the image that was released. */
    @Test
    void buildFileOnlySaysWhereTheImageComesFrom() throws IOException {
        Map<String, Object> build = yaml(Files.readString(BUILD));

        assertThat(build)
                .isEqualTo(
                        Map.of(
                                "services",
                                Map.of(
                                        "postfly",
                                        Map.of(
                                                "image",
                                                "postfly:local",
                                                "build",
                                                Map.of("context", "..")))));
        assertThat(postfly.get("image")).isNotEqualTo("postfly:local");
        assertThat(BUILD.resolveSibling("..").resolve("Dockerfile")).isRegularFile();
    }

    /**
     * The load test takes its two services from the Compose file. Compose takes no volume from
     * there, so the load test names each one again.
     */
    @Test
    void loadTestRunsWhatTheComposeFileStartsBuiltFromTheCheckout() throws IOException {
        // "!reset" is Compose's own: it empties what the other file has.
        Map<String, Object> loadTest = yaml(Files.readString(LOAD_TEST).replace("!reset ", ""));
        Map<String, Object> services = map(loadTest.get("services"));
        Map<String, Object> itsPostfly = map(services.get("postfly"));

        for (String service : List.of("postgres", "postfly")) {
            assertThat(map(services.get(service)).get("extends"))
                    .isEqualTo(Map.of("file", "../compose.yml", "service", service));
        }
        assertThat(LOAD_TEST.resolveSibling("../compose.yml").normalize())
                .isEqualTo(COMPOSE.normalize());
        assertThat(itsPostfly.get("image")).isEqualTo("postfly:local");
        Path context = Path.of((String) map(itsPostfly.get("build")).get("context"));
        assertThat(LOAD_TEST.resolveSibling(context).normalize().resolve("Dockerfile"))
                .isEqualTo(DOCKERFILE.normalize());
        assertThat(map(loadTest.get("volumes")).keySet())
                .as("the volumes of the services that it takes over")
                .containsAll(map(compose.get("volumes")).keySet());
        assertThat(loadTest.get("name"))
                .as("a project of its own, away from the data of a Postfly that runs")
                .isEqualTo("postfly-loadtest")
                .isNotEqualTo(compose.get("name"));
        assertThat(list(itsPostfly.get("ports"))).as("it publishes no port").isEmpty();
    }

    @Test
    void commandsNameComposeFilesThatAreThere() throws IOException {
        List<String> missing = new ArrayList<>();
        List<String> named = new ArrayList<>();
        for (Path file : filesWithCommands()) {
            // The script of the load test goes to its own folder first.
            Path from = file.equals(LOAD_TEST_SCRIPT) ? file.getParent() : ROOT;
            Matcher option = FILE_OPTION.matcher(Files.readString(file));
            while (option.find()) {
                named.add(ROOT.relativize(file) + ": " + option.group(1));
                if (!Files.isRegularFile(from.resolve(option.group(1)))) {
                    missing.add("%s: %s is not there".formatted(file, option.group(1)));
                }
            }
        }

        assertThat(missing).isEmpty();
        assertThat(named)
                .as("the files that were looked for")
                .contains(
                        "CONTRIBUTING.md: deploy/compose.yml",
                        "CONTRIBUTING.md: deploy/compose.build.yml",
                        "AGENTS.md: deploy/compose.build.yml",
                        "docs/configuration.md: deploy/compose.yml",
                        "deploy/compose.build.yml: deploy/compose.build.yml",
                        "deploy/loadtest/README.md: deploy/loadtest/compose.yml",
                        "deploy/loadtest/run.sh: compose.yml");
    }

    /** The name that the Compose file had before. */
    @Test
    void nothingNamesTheComposeFileByItsOldName() throws IOException {
        List<Path> files = new ArrayList<>(filesWithCommands());
        files.addAll(List.of(COMPOSE, LOAD_TEST, DOCKERFILE, ROOT.resolve(".dockerignore")));

        for (Path file : files) {
            assertThat(Files.readString(file)).as(file.toString()).doesNotContain("docker-compose");
        }
    }

    /** As someone starts it who has just downloaded the file: with no settings at all. */
    @Test
    void ciStartsTheComposeFilesWithNoSettings() throws IOException {
        Map<String, Object> job = map(map(yaml(Files.readString(CI)).get("jobs")).get("docker"));

        assertThat(map(job.get("env")).get("COMPOSE_FILE"))
                .isEqualTo("deploy/compose.yml:deploy/compose.build.yml");
        assertThat(commandsOfTheDockerJob())
                .anyMatch(run -> run.startsWith("docker compose up --build --detach --wait"))
                .anyMatch(run -> run.contains("/data/encryption.key"))
                .noneMatch(run -> run.contains(".env"))
                .noneMatch(run -> run.contains("ENCRYPTION_KEY"))
                .noneMatch(run -> FILE_OPTION.matcher(run).find());
        assertThat(Files.readString(ROOT.resolve(".gitignore")))
                .as("the checkout has no file with settings")
                .contains("\n.env*\n");
        assertThat(Files.readString(LOAD_TEST_SCRIPT)).doesNotContain("ENCRYPTION_KEY");
    }

    /**
     * What the quickstart promises: Postfly, started with no settings, receives a webhook and
     * delivers it. The test reaches Postfly by the name of its service, at the port of the image.
     */
    @Test
    void ciReceivesAndDeliversAWebhookThroughTheComposeFiles() throws IOException {
        Path script = ROOT.resolve("deploy/quickstart-test.sh");
        List<String> commands = commandsOfTheDockerJob();
        int started = -1;
        for (int i = 0; i < commands.size() && started < 0; i++) {
            if (commands.get(i).startsWith("docker compose up --build")) {
                started = i;
            }
        }

        assertThat(started).as("CI starts the Compose files").isNotNegative();
        assertThat(commands.subList(started, commands.size()))
                .contains("deploy/quickstart-test.sh");
        assertThat(script).isExecutable();
        assertThat(map(compose.get("services"))).containsKey("postfly");
        assertThat(runtimeStage()).contains("\nEXPOSE 8080\n");
        assertThat(Files.readString(script)).contains("\nSELF=http://postfly:8080\n");
    }

    /**
     * The README starts Postfly as the quickstart does, and the guide to contributing builds it
     * from the checkout.
     */
    @Test
    void readmeStartsPostflyAsTheQuickstartDoes() throws IOException {
        assertThat(codeOf(README, "Quickstart")).isEqualTo(codeOf(QUICKSTART, "Start Postfly"));
        assertThat(blockAfter(README, "### With a PostgreSQL of your own", "sh"))
                .isEqualTo(blockAfter(QUICKSTART, "\n## Without Compose\n", "sh"));
        assertThat(codeOf(CONTRIBUTING, "Development"))
                .containsExactly(
                        "git clone https://github.com/postflyhq/postfly.git",
                        "cd postfly",
                        "docker compose -f deploy/compose.yml -f deploy/compose.build.yml up"
                                + " --build");
        assertThat(inOneLine(Files.readString(ROOT.resolve("AGENTS.md"))))
                .contains(
                        "`docker compose -f deploy/compose.yml -f deploy/compose.build.yml up"
                                + " --build`");
    }

    /** As someone starts Postfly who has Docker and nothing else, the quickstart above all. */
    @Test
    void quickstartStartsTheComposeFileOfTheRepositoryAsItIs() throws IOException {
        List<String> commands = codeOf(QUICKSTART, "Start Postfly");
        Matcher download =
                Pattern.compile(
                                "curl -fsSLO https://raw\\.githubusercontent\\.com/([\\w-]+)"
                                        + "/postfly/main/(\\S+)")
                        .matcher(commands.get(0));

        assertThat(download.matches()).as(commands.get(0)).isTrue();
        assertThat(ROOT.resolve(download.group(2)).normalize()).isEqualTo(COMPOSE.normalize());
        assertThat(COMPOSE.getFileName())
                .as("a name that Compose finds by itself in the folder")
                .hasToString("compose.yml");
        assertThat(postfly.get("image"))
                .isEqualTo("ghcr.io/" + download.group(1) + "/postfly:latest");
        assertThat(commands).containsExactly(commands.get(0), "docker compose up -d");
    }

    /**
     * The quickstart delivers to Postfly itself, by the name of its service, so that a new user
     * needs no other program. The test of the quickstart in CI does the same.
     */
    @Test
    void quickstartDeliversToPostflyByTheNameOfItsService() throws IOException {
        String self = "http://postfly:8080";

        assertThat(inOneLine(Files.readString(QUICKSTART)))
                .contains("write `" + self + "` in the place of `http://localhost:8080`.");
        assertThat(map(compose.get("services"))).containsKey("postfly");
        assertThat(list(postfly.get("ports"))).containsExactly("8080:8080");
        assertThat(Files.readString(ROOT.resolve("deploy/quickstart-test.sh")))
                .contains("\nSELF=" + self + "\n");
    }

    /** Postfly without Compose starts as the Compose file starts it, with a database of its own. */
    @Test
    void dockerRunOfTheQuickstartStartsPostflyAsTheComposeFileDoes() throws IOException {
        List<String> words = new ArrayList<>();
        Matcher word =
                SHELL_WORD.matcher(
                        String.join(" ", codeOf(QUICKSTART, "Without Compose")).replace("\\", ""));
        while (word.find()) {
            words.add(word.group(1) != null ? word.group(1) : word.group(2));
        }
        Map<String, String> options = new LinkedHashMap<>();
        List<String> settings = new ArrayList<>();
        for (int i = 2; i < words.size() - 1; i++) {
            String option = words.get(i);
            if (option.equals("-e")) {
                String setting = words.get(++i);
                settings.add(setting.substring(0, setting.indexOf('=')));
            } else if (option.startsWith("-") && !option.equals("-d")) {
                options.put(option, words.get(++i));
            }
        }

        assertThat(words.subList(0, 2)).containsExactly("docker", "run");
        assertThat(words.getLast()).isEqualTo(postfly.get("image"));
        assertThat(settings)
                .containsExactlyInAnyOrder(
                        "POSTFLY_DATABASE_URL",
                        "POSTFLY_DATABASE_USERNAME",
                        "POSTFLY_DATABASE_PASSWORD");
        assertThat(map(postfly.get("environment"))).containsKeys(settings.toArray(String[]::new));
        assertThat(options)
                .containsEntry("--name", "postfly")
                .containsEntry("--restart", String.valueOf(postfly.get("restart")))
                .containsEntry(
                        "--stop-timeout",
                        String.valueOf(postfly.get("stop_grace_period")).replace("s", ""))
                .containsEntry("-p", String.valueOf(list(postfly.get("ports")).getFirst()))
                .containsEntry("-v", String.valueOf(list(postfly.get("volumes")).getFirst()));
        assertThat(inOneLine(Files.readString(QUICKSTART)))
                .contains("It needs PostgreSQL 18 or newer");
    }

    /**
     * The guide to security puts Caddy in front of the Postfly of the Compose file, and Postfly
     * believes the headers of a proxy from the address of Caddy and from no other.
     */
    @Test
    void securityGuidePutsCaddyInFrontOfThePostflyOfTheComposeFile() throws IOException {
        String override = blockAfter(SECURITY, "`compose.override.yml`:", "yaml");
        String caddyfile = blockAfter(SECURITY, "`caddy/Caddyfile`:", "text");
        Map<String, Object> merged = yaml(override.replace("!reset ", ""));
        Map<String, Object> services = map(merged.get("services"));
        Map<String, Object> environment = map(map(services.get("postfly")).get("environment"));
        Object caddy = map(map(map(services.get("caddy")).get("networks")).get("default"));
        Map<String, Object> network =
                map(map(map(merged.get("networks")).get("default")).get("ipam"));
        String address = (String) map(caddy).get("ipv4_address");
        String block = (String) map(list(network.get("config")).getFirst()).get("subnet");
        String site = caddyfile.substring(0, caddyfile.indexOf(" {\n"));
        String settings = new ClassPathResource("application.yml").getContentAsString(UTF_8);

        assertThat(override).as("reached through Caddy alone").contains("    ports: !reset []\n");
        assertThat(map(compose.get("services"))).containsKey("postfly").doesNotContainKey("caddy");
        assertThat(environment)
                .containsEntry("POSTFLY_TRUSTED_PROXIES", address)
                .containsEntry("POSTFLY_PUBLIC_URL", "https://" + site);
        for (String name : environment.keySet()) {
            assertThat(settings).as("application.yml reads " + name).contains("${" + name + ":");
        }
        assertThat(inBlock(address, block)).as("%s is in %s", address, block).isTrue();
        assertThat(caddyfile).contains("\treverse_proxy postfly:8080\n");
        assertThat(list(postfly.get("ports"))).containsExactly("8080:8080");
        assertThat(map(merged.get("volumes")).keySet())
                .doesNotContainAnyElementsOf(map(compose.get("volumes")).keySet());
        assertThat(blockAfter(SECURITY, "### The webhooks for everyone", "text"))
                .startsWith(site + " {\n")
                .contains("\t\tnot path /in/*\n");
    }

    /** The commands of the guide to backups go by the names that the Compose file gives. */
    @Test
    void backupGuideGoesByTheNamesOfTheComposeFile() throws IOException {
        String guide = Files.readString(BACKUP);
        Map<String, Object> database = map(postgres.get("environment"));
        String names =
                "-U %s -d %s".formatted(database.get("POSTGRES_USER"), database.get("POSTGRES_DB"));
        String image = (String) postfly.get("image");

        assertThat(guide)
                .contains("docker compose cp postfly:/data/encryption.key encryption.key\n")
                .contains("docker compose exec -T postgres pg_dump " + names + " --format=custom")
                .contains("docker compose up -d --wait postgres\n")
                .contains("pg_restore " + names + " --no-owner --exit-on-error < postfly.dump\n")
                .contains("echo \"POSTFLY_ENCRYPTION_KEY=$(cat encryption.key)\" >> .env\n")
                .containsPattern(
                        "\n    image: "
                                + Pattern.quote(image.substring(0, image.lastIndexOf(':') + 1))
                                + "\\d+\\.\\d+\\.\\d+\n");
        assertThat(image).endsWith(":latest");
        assertThat(list(postfly.get("volumes"))).contains("postfly-data:/data");
        assertThat(list(postfly.get("env_file")))
                .as("the key in .env reaches Postfly")
                .containsExactly(Map.of("path", ".env", "required", false));
    }

    /** The last stage of the Dockerfile: what the image is. */
    private static String runtimeStage() {
        return dockerfile.substring(dockerfile.lastIndexOf("\nFROM "));
    }

    /** The lines of the first block of shell commands below a heading of the second level. */
    private static List<String> codeOf(Path guide, String heading) throws IOException {
        String text = Files.readString(guide);
        int start = text.indexOf("\n## " + heading + "\n");
        assertThat(start).as("%s has a section %s", guide, heading).isPositive();
        int block = text.indexOf("```sh\n", start) + "```sh\n".length();
        int end = text.indexOf("\n## ", start + 1);
        assertThat(block)
                .as("%s has commands", heading)
                .isBetween(start, end < 0 ? text.length() : end);
        return text.substring(block, text.indexOf("\n```\n", block)).lines().toList();
    }

    /** The first block of a language after a text of a guide. */
    private static String blockAfter(Path guide, String text, String language) throws IOException {
        String page = Files.readString(guide);
        int at = page.indexOf(text);
        assertThat(at).as("%s has %s", guide, text).isPositive();
        String fence = "```" + language + "\n";
        int block = page.indexOf(fence, at) + fence.length();
        return page.substring(block, page.indexOf("\n```\n", block) + 1);
    }

    /** Whether an IPv4 address is in a block such as {@code 172.31.250.0/24}. */
    private static boolean inBlock(String address, String block) throws IOException {
        String[] parts = block.split("/");
        int bits = Integer.parseInt(parts[1]);
        int mask = bits == 0 ? 0 : -1 << (32 - bits);
        return (ipv4(address) & mask) == (ipv4(parts[0]) & mask);
    }

    private static int ipv4(String address) throws IOException {
        byte[] bytes = InetAddress.getByName(address).getAddress();
        assertThat(bytes).as("%s is an IPv4 address", address).hasSize(4);
        return ByteBuffer.wrap(bytes).getInt();
    }

    /** What the job of CI that builds the image runs, step by step. */
    private static List<String> commandsOfTheDockerJob() throws IOException {
        Map<String, Object> job = map(map(yaml(Files.readString(CI)).get("jobs")).get("docker"));
        List<String> commands = new ArrayList<>();
        for (Object step : list(job.get("steps"))) {
            Object run = map(step).get("run");
            if (run != null) {
                commands.add((String) run);
            }
        }
        return commands;
    }

    /** The guides, the workflow and the scripts: what has commands for Compose. */
    private static List<Path> filesWithCommands() throws IOException {
        List<Path> files = new ArrayList<>();
        files.add(README);
        files.add(CONTRIBUTING);
        files.add(ROOT.resolve("AGENTS.md"));
        files.add(ROOT.resolve("deploy/loadtest/README.md"));
        files.add(LOAD_TEST_SCRIPT);
        files.add(BUILD);
        files.add(CI);
        try (Stream<Path> docs = Files.list(ROOT.resolve("docs"))) {
            docs.filter(page -> page.toString().endsWith(".md")).sorted().forEach(files::add);
        }
        return files;
    }

    /** Compose puts nothing into a comment, so a {@code $} there is only a character. */
    private static String withoutComments(String yaml) {
        StringBuilder kept = new StringBuilder();
        yaml.lines()
                .filter(line -> !line.strip().startsWith("#"))
                .forEach(line -> kept.append(line).append('\n'));
        return kept.toString();
    }

    /** A text without its line breaks, so that a sentence is found wherever its lines end. */
    private static String inOneLine(String text) {
        return text.replaceAll("\\s+", " ");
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
