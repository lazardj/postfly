package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Where the encryption key of an instance comes from, and what the database makes of it.
 *
 * <p>The check of the key is the row of the real database. A test begins with a database that was
 * never set up with a key, and the row of the application that all tests share is put back when it
 * is done. {@link EncryptionKeyStartTests} starts Postfly as a whole.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class EncryptionKeysTests {

    /** The bytes 1 to 32, and another key. */
    private static final String KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";

    private static final String OTHER_KEY = "IB8eHRwbGhkYFxYVFBMSERAPDg0MCwoJCAcGBQQDAgE=";

    /** Worked out outside Postfly, see {@link KeyCheckTests}. */
    private static final String CHECK_OF_KEY =
            "465d41b554ea9f1edf2802fda86821a108451a030f5fc5a62fb2d834d0ac0ca5";

    /** The check of the key that the tests run with (config/application.yml), worked out so too. */
    private static final String CHECK_OF_THE_KEY_OF_THE_TESTS =
            "3686fdff75dbbe5364b7b817fd8b57a60b791a70a574adb80dafd581d50c4ff7";

    private static final String MADE_A_KEY = "Postfly made a new encryption key and keeps it in ";

    @Autowired private InstanceSettingRepository settings;

    @Autowired private JdbcClient jdbc;

    @TempDir private Path temp;

    private Path folder;
    private Path file;
    private Optional<String> checkOfTheTests;

    @BeforeEach
    void beginWithADatabaseThatWasNeverSetUp() {
        folder = temp.resolve("data");
        file = folder.resolve("encryption.key");
        checkOfTheTests = check();
        forgetTheCheck();
    }

    @AfterEach
    void putTheCheckOfTheTestsBack() throws IOException {
        forgetTheCheck();
        checkOfTheTests.ifPresent(this::setUpWith);
        if (Files.isDirectory(folder)) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    // The application that all tests share

    @Test
    void applicationOfTheTestsHasWrittenTheCheckOfItsKeyWhenItStarted() {
        assertThat(checkOfTheTests).contains(CHECK_OF_THE_KEY_OF_THE_TESTS);
    }

    // The key of the environment

    @Test
    void keyOfTheEnvironmentSetsUpADatabaseAndWritesNothingDown() {
        SecretKey key = keys(KEY).resolve();

        assertThat(EncryptionKey.base64(key)).isEqualTo(KEY);
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(folder).as("not even the folder is created").doesNotExist();
    }

    @Test
    void keyOfTheEnvironmentIsTakenAgainByTheDatabaseThatItSetUp() {
        keys(KEY).resolve();

        SecretKey again = keys(" " + KEY + "\n").resolve();

        assertThat(EncryptionKey.base64(again)).isEqualTo(KEY);
        assertThat(check()).contains(CHECK_OF_KEY);
    }

    @Test
    void anotherKeyInTheEnvironmentIsRefused(CapturedOutput output) {
        keys(KEY).resolve();

        assertRefused(
                keys(OTHER_KEY),
                refusal -> {
                    assertThat(refusal)
                            .hasMessage(
                                    "The encryption key does not match the one that this database"
                                            + " was set up with. It comes from"
                                            + " POSTFLY_ENCRYPTION_KEY.");
                    assertThat(refusal.getAction())
                            .contains("Set POSTFLY_ENCRYPTION_KEY to the original key.")
                            .contains(
                                    "take the variable away and restore "
                                            + file
                                            + " from your backup");
                });
        assertThat(check()).as("the database keeps the check that it has").contains(CHECK_OF_KEY);
        assertThat(folder).doesNotExist();
        assertThat(output).doesNotContain(KEY).doesNotContain(OTHER_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "this-is-the-passphrase-of-the-admin"})
    void keyOfTheEnvironmentThatIsNoneIsRefusedBeforeTheDatabaseIsSetUp(String value) {
        assertRefused(
                keys(value),
                refusal -> {
                    assertThat(refusal).hasMessage("POSTFLY_ENCRYPTION_KEY is not valid Base64.");
                    assertThat(refusal.getAction())
                            .contains(
                                    "Set POSTFLY_ENCRYPTION_KEY to the key that this instance was"
                                            + " set up")
                            .contains("Without POSTFLY_ENCRYPTION_KEY, Postfly makes one")
                            .contains("keeps it in " + file)
                            .contains("openssl rand -base64 32")
                            .doesNotContain(value);
                });
        assertThat(check()).isEmpty();
        assertThat(folder).doesNotExist();
    }

    @Test
    void keyOfTheEnvironmentOfTheWrongLengthIsRefused() {
        assertRefused(
                keys("AQIDBAUGBwgJCgsMDQ4PEA=="),
                refusal ->
                        assertThat(refusal)
                                .hasMessage(
                                        "POSTFLY_ENCRYPTION_KEY must be the Base64 form of exactly"
                                                + " 32 bytes, but it decodes to 16."));
        assertThat(check()).isEmpty();
    }

    @Test
    void keyOfTheEnvironmentWinsOverTheFileAndLeavesItAlone() throws IOException {
        write(OTHER_KEY + "\n");

        SecretKey key = keys(KEY).resolve();

        assertThat(EncryptionKey.base64(key)).isEqualTo(KEY);
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(file).hasContent(OTHER_KEY + "\n");
    }

    @Test
    void wrongKeyInTheEnvironmentIsNotHelpedOutByTheFile() throws IOException {
        setUpWith(CHECK_OF_KEY);
        write(KEY + "\n");

        assertRefused(
                keys(OTHER_KEY),
                refusal ->
                        assertThat(refusal)
                                .hasMessageEndingWith("It comes from POSTFLY_ENCRYPTION_KEY."));
        assertThat(file).hasContent(KEY + "\n");
    }

    // The key of the file

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void keyOfTheFileSetsUpADatabaseWithoutAKeyInTheEnvironment(String variable)
            throws IOException {
        write(KEY + "\n");

        SecretKey key = keys(variable).resolve();

        assertThat(EncryptionKey.base64(key)).isEqualTo(KEY);
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(file).hasContent(KEY + "\n");
    }

    @Test
    void anotherKeyInTheFileIsRefusedAndStaysWhereItIs(CapturedOutput output) throws IOException {
        setUpWith(CHECK_OF_KEY);
        write(OTHER_KEY + "\n");

        assertRefused(
                keys(""),
                refusal -> {
                    assertThat(refusal)
                            .hasMessage(
                                    "The encryption key does not match the one that this database"
                                            + " was set up with. It comes from "
                                            + file
                                            + ".");
                    assertThat(refusal.getAction())
                            .isEqualTo(
                                    "Restore "
                                            + file
                                            + " from your backup, or set POSTFLY_ENCRYPTION_KEY to"
                                            + " the original key.");
                });
        assertThat(file)
                .as("a key file is never deleted for being wrong")
                .hasContent(OTHER_KEY + "\n");
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(output).doesNotContain(OTHER_KEY);
    }

    @Test
    void fileThatHasNoKeyIsRefusedAndNoKeyIsMadeInItsPlace() throws IOException {
        write("not a key");

        assertRefused(
                keys(""),
                refusal ->
                        assertThat(refusal)
                                .hasMessage("The key file " + file + " is not valid Base64."));
        assertThat(file).hasContent("not a key");
        assertThat(check()).isEmpty();
    }

    // A key that is made

    @Test
    void newInstanceMakesItsKeyAndKeepsItInAFileOfItsOwner(CapturedOutput output)
            throws IOException {
        SecretKey key = keys("").resolve();

        String written = Files.readString(file);
        assertThat(written).isEqualTo(EncryptionKey.base64(key) + "\n");
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        assertThat(check()).contains(KeyCheck.of(key));
        assertThat(output)
                .contains("WARN")
                .contains(MADE_A_KEY + file + ". Back this file up")
                .doesNotContain(written.strip());
        assertThat(output.toString().split(MADE_A_KEY, -1)).as("it says so once").hasSize(2);
    }

    @Test
    void nextStartUsesTheKeyThatWasMadeAndMakesNoOther(CapturedOutput output) throws IOException {
        SecretKey made = keys("").resolve();
        String written = Files.readString(file);

        SecretKey again = keys("").resolve();

        assertThat(again).isEqualTo(made);
        assertThat(file).hasContent(written);
        assertThat(output.toString().split(MADE_A_KEY, -1)).as("only the first start").hasSize(2);
    }

    @Test
    void everyNewInstanceMakesAKeyOfItsOwn() {
        SecretKey one = keys("").resolve();
        forgetTheCheck();
        folder = temp.resolve("other");

        SecretKey other = keys("").resolve();

        assertThat(other).isNotEqualTo(one);
    }

    @Test
    void keyThatWasMadeCanBeMovedIntoTheEnvironment() throws IOException {
        keys("").resolve();
        String written = Files.readString(file).strip();
        Files.delete(file);

        SecretKey key = keys(written).resolve();

        assertThat(EncryptionKey.base64(key)).isEqualTo(written);
        assertThat(file).doesNotExist();
    }

    // A key that is gone

    /**
     * The volume with the key file was lost or is not mounted. A new key would start, and it could
     * read none of the secrets that the database has.
     */
    @Test
    void noKeyIsMadeForADatabaseThatWasSetUpWithOne(CapturedOutput output) {
        setUpWith(CHECK_OF_KEY);

        assertRefused(
                keys(""),
                refusal -> {
                    assertThat(refusal)
                            .hasMessage(
                                    "This database was set up with an encryption key, and Postfly"
                                        + " has none: POSTFLY_ENCRYPTION_KEY is not set, and there"
                                        + " is no "
                                            + file
                                            + ".");
                    assertThat(refusal.getAction())
                            .contains("Restore " + file + " from your backup")
                            .contains("or set POSTFLY_ENCRYPTION_KEY to the original key")
                            .contains("check that the volume is mounted at " + folder + ".")
                            .contains("Postfly makes no new key for this database");
                });
        assertThat(folder).as("no key file, and no folder for one").doesNotExist();
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(output).doesNotContain(MADE_A_KEY);
    }

    @Test
    void noKeyIsMadeInAnEmptyFolderForSuchADatabaseEither() throws IOException {
        setUpWith(CHECK_OF_KEY);
        Files.createDirectories(folder);

        assertRefused(keys(""), refusal -> assertThat(refusal).hasMessageContaining("has none"));
        assertThat(folder).isEmptyDirectory();
    }

    // A key that cannot be kept

    @Test
    void databaseIsNotSetUpWithAKeyThatCouldNotBeWrittenDown(CapturedOutput output)
            throws IOException {
        assumeFalse("root".equals(System.getProperty("user.name")), "root writes everywhere");
        Files.createDirectories(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));

        assertRefused(
                keys(""),
                refusal -> {
                    assertThat(refusal)
                            .hasMessage(
                                    "Postfly cannot keep an encryption key: it cannot write "
                                            + file
                                            + " (AccessDeniedException).");
                    assertThat(refusal.getAction()).contains("Or set POSTFLY_ENCRYPTION_KEY.");
                });
        assertThat(check())
                .as("or the next start would be refused for a key that is gone")
                .isEmpty();
        assertThat(output).doesNotContain(MADE_A_KEY);
    }

    // Instances that start at the same moment

    /**
     * Another instance, with a data folder of its own, sets the database up between the look of
     * this one and its own try. This one has made a key by then, and nothing was stored with it.
     */
    @Test
    void instanceThatWasNotFirstIsRefusedAndKeepsNoKeyOfItsOwn(CapturedOutput output) {
        InstanceSettingRepository whereAnotherOneIsFirst =
                mock(InstanceSettingRepository.class, delegatesTo(settings));
        doAnswer(
                        look -> {
                            boolean setUp = settings.existsById(KeyCheck.NAME);
                            setUpWith(CHECK_OF_KEY);
                            return setUp;
                        })
                .when(whereAnotherOneIsFirst)
                .existsById(KeyCheck.NAME);
        EncryptionKeys keys = new EncryptionKeys("", new KeyFile(folder), whereAnotherOneIsFirst);

        assertRefused(
                keys,
                refusal -> {
                    assertThat(refusal)
                            .hasMessage(
                                    "The encryption key does not match the one that this database"
                                        + " was set up with. Another instance set the database up"
                                        + " at the same moment, with a key of its own.");
                    assertThat(refusal.getAction())
                            .contains("Instances that share a database share one key.")
                            .contains("set POSTFLY_ENCRYPTION_KEY to the same key at both")
                            .contains("one data folder (POSTFLY_DATA_DIR)")
                            .contains("The key that this instance made is deleted.");
                });
        assertThat(file).doesNotExist();
        assertThat(check()).contains(CHECK_OF_KEY);
        assertThat(output)
                .as("nobody is told to back up a key that is gone")
                .doesNotContain(MADE_A_KEY);
    }

    /**
     * Another instance, with the same data folder, sets the database up between the look of this
     * one for the file and its look at the database. It wrote its file before its check, so the
     * file is there when the check is.
     */
    @Test
    void instanceThatWasNotFirstTakesTheKeyOfTheOneThatSharesItsFolder(CapturedOutput output)
            throws IOException {
        InstanceSettingRepository whereAnotherOneIsFirst =
                mock(InstanceSettingRepository.class, delegatesTo(settings));
        doAnswer(
                        look -> {
                            write(KEY + "\n");
                            setUpWith(CHECK_OF_KEY);
                            return settings.existsById(KeyCheck.NAME);
                        })
                .when(whereAnotherOneIsFirst)
                .existsById(KeyCheck.NAME);
        EncryptionKeys keys = new EncryptionKeys("", new KeyFile(folder), whereAnotherOneIsFirst);

        SecretKey key = keys.resolve();

        assertThat(EncryptionKey.base64(key)).isEqualTo(KEY);
        assertThat(file).hasContent(KEY + "\n");
        assertThat(output).doesNotContain(MADE_A_KEY);
    }

    @Test
    void instancesWithOneDataFolderThatStartTogetherAllHaveOneKey(CapturedOutput output)
            throws Exception {
        List<Outcome> outcomes = startTogether(8, instance -> folder);

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.refusal()).isNull());
        SecretKey kept = new KeyFile(folder).read().orElseThrow();
        assertThat(outcomes).extracting(Outcome::key).containsOnly(kept);
        assertThat(check()).contains(KeyCheck.of(kept));
        assertThat(output.toString().split(MADE_A_KEY, -1)).as("one of them made it").hasSize(2);
    }

    @Test
    void ofInstancesWithFoldersOfTheirOwnThatStartTogetherOneSetsTheDatabaseUp() throws Exception {
        List<Outcome> outcomes = startTogether(8, instance -> temp.resolve("data-" + instance));

        List<Outcome> started = outcomes.stream().filter(o -> o.refusal() == null).toList();
        assertThat(started).hasSize(1);
        Outcome first = started.getFirst();
        assertThat(check()).contains(KeyCheck.of(first.key()));
        assertThat(new KeyFile(first.folder()).read()).contains(first.key());
        assertThat(outcomes)
                .filteredOn(outcome -> outcome.refusal() != null)
                .hasSize(7)
                .allSatisfy(outcome -> {
                    assertThat(outcome.refusal().getMessage())
                            .containsAnyOf(
                                    "Another instance set the database up at the same moment",
                                    "This database was set up with an encryption key, and Postfly"
                                            + " has none");
                    assertThat(outcome.folder().resolve("encryption.key")).doesNotExist();
                });
    }

    // A key that is lost for good

    /** The command of docs/configuration.md, and what the guide says comes of it. */
    @Test
    void commandOfTheGuideLetsADatabaseBeSetUpWithANewKey() throws IOException {
        Path guide = Path.of("..", "docs", "configuration.md");
        assumeTrue(Files.exists(guide), "docs/configuration.md is not next to the backend folder");
        Matcher command =
                Pattern.compile("psql -U postfly -c \"(DELETE FROM instance_settings [^\"]+)\"")
                        .matcher(Files.readString(guide));
        assertThat(command.find()).as("the guide has the command").isTrue();
        setUpWith(CHECK_OF_KEY);
        assertRefused(keys(""), refusal -> assertThat(refusal).hasMessageContaining("has none"));

        int deleted = jdbc.sql(command.group(1)).update();

        assertThat(deleted).isEqualTo(1);
        SecretKey made = keys("").resolve();
        assertThat(check()).contains(KeyCheck.of(made)).isNotEqualTo(Optional.of(CHECK_OF_KEY));
        assertThat(new KeyFile(folder).read()).contains(made);
    }

    // The data folder

    @Test
    void dataFolderIsDataBelowTheWorkingFolderUnlessItIsSet() {
        Path here = Path.of("").toAbsolutePath();

        assertRefused(
                new EncryptionKeys("not base64!", "", settings),
                refusal ->
                        assertThat(refusal.getAction())
                                .contains("keeps it in " + here.resolve("data/encryption.key")));
        assertRefused(
                new EncryptionKeys("not base64!", " " + folder + " ", settings),
                refusal -> assertThat(refusal.getAction()).contains("keeps it in " + file + "."));
    }

    private record Outcome(Path folder, SecretKey key, InvalidEncryptionKeyException refusal) {}

    private List<Outcome> startTogether(int instances, IntFunction<Path> folderOf)
            throws InterruptedException, ExecutionException {
        CyclicBarrier together = new CyclicBarrier(instances);
        List<Callable<Outcome>> starts = new ArrayList<>();
        for (int i = 0; i < instances; i++) {
            Path itsFolder = folderOf.apply(i);
            starts.add(() -> {
                EncryptionKeys keys = new EncryptionKeys("", new KeyFile(itsFolder), settings);
                together.await();
                try {
                    return new Outcome(itsFolder, keys.resolve(), null);
                } catch (InvalidEncryptionKeyException refusal) {
                    return new Outcome(itsFolder, null, refusal);
                }
            });
        }
        List<Outcome> outcomes = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(instances)) {
            for (Future<Outcome> start : threads.invokeAll(starts)) {
                outcomes.add(start.get());
            }
        }
        return outcomes;
    }

    private EncryptionKeys keys(String variable) {
        return new EncryptionKeys(variable, new KeyFile(folder), settings);
    }

    private static void assertRefused(
            EncryptionKeys keys, Consumer<InvalidEncryptionKeyException> refusal) {
        assertThatThrownBy(keys::resolve)
                .isInstanceOfSatisfying(
                        InvalidEncryptionKeyException.class,
                        thrown -> {
                            assertThat(thrown).hasNoCause();
                            refusal.accept(thrown);
                        });
    }

    private Optional<String> check() {
        return jdbc.sql("SELECT value FROM instance_settings WHERE name = 'encryption_key_check'")
                .query(String.class)
                .optional();
    }

    private void forgetTheCheck() {
        jdbc.sql("DELETE FROM instance_settings WHERE name = 'encryption_key_check'").update();
    }

    private void setUpWith(String check) {
        jdbc.sql(
                        "INSERT INTO instance_settings (name, value)"
                                + " VALUES ('encryption_key_check', ?) ON CONFLICT DO NOTHING")
                .param(check)
                .update();
    }

    private void write(String content) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(file, content);
    }
}
