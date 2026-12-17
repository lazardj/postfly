package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.postfly.IntegrationTest;
import org.postfly.PostflyApplication;
import org.postfly.SecondPostfly;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The encryption key at a real start of Postfly: each test starts Postfly as a whole, on a database
 * of its own that has no tables yet, in the PostgreSQL of the tests.
 *
 * <p>{@link EncryptionKeysTests} has every case of where the key comes from. These are the ones of
 * the plan, to show that a start goes by them.
 */
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class EncryptionKeyStartTests {

    private static final String KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";
    private static final String OTHER_KEY = "IB8eHRwbGhkYFxYVFBMSERAPDg0MCwoJCAcGBQQDAgE=";

    /** No key in the environment. The tests have one by themselves (config/application.yml). */
    private static final String NO_KEY = "";

    private static final String MADE_A_KEY = "Postfly made a new encryption key and keeps it in ";

    @Autowired private JdbcConnectionDetails database;

    @Autowired private JdbcClient jdbc;

    @TempDir private Path temp;

    private final List<ConfigurableApplicationContext> started = new ArrayList<>();
    private String name;
    private Path folder;
    private Path file;

    @BeforeEach
    void createADatabase() {
        name = "key_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.sql("CREATE DATABASE " + name).update();
        folder = temp.resolve("data");
        file = folder.resolve("encryption.key");
    }

    @AfterEach
    void dropTheDatabase() {
        started.forEach(ConfigurableApplicationContext::close);
        jdbc.sql("DROP DATABASE " + name + " WITH (FORCE)").update();
    }

    @Test
    void newInstanceMakesAKeyFileAndSetsItsDatabaseUp(CapturedOutput output) throws IOException {
        ConfigurableApplicationContext postfly = start(NO_KEY, folder);

        assertThat(postfly.isRunning()).isTrue();
        String written = Files.readString(file);
        assertThat(written).matches("[A-Za-z0-9+/]{43}=\n");
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        assertThat(checkOf(postfly))
                .isEqualTo(KeyCheck.of(new KeyFile(folder).read().orElseThrow()))
                .hasSize(64);
        assertThat(output)
                .contains(MADE_A_KEY + file + ". Back this file up")
                .doesNotContain(written.strip());
    }

    @Test
    void nextStartWithTheSameDataFolderUsesTheSameKey(CapturedOutput output) throws IOException {
        ConfigurableApplicationContext first = start(NO_KEY, folder);
        EncryptedValue secret = first.getBean(SecretCipher.class).encrypt("the secret of a source");
        String written = Files.readString(file);
        first.close();

        ConfigurableApplicationContext second = start(NO_KEY, folder);

        assertThat(second.getBean(SecretCipher.class).decryptToString(secret))
                .isEqualTo("the secret of a source");
        assertThat(file).hasContent(written);
        assertThat(output.toString().split(MADE_A_KEY, -1))
                .as("a key was made at the first start only")
                .hasSize(2);
    }

    /** The volume of the key file is lost, or it is not mounted. */
    @Test
    void startIsRefusedWhenTheKeyOfTheDatabaseIsGoneAndNoKeyIsMade(CapturedOutput output) {
        start(NO_KEY, folder).close();
        Path empty = temp.resolve("empty");

        assertThatThrownBy(() -> start(NO_KEY, empty))
                .rootCause()
                .isInstanceOf(InvalidEncryptionKeyException.class);

        Path missing = empty.resolve("encryption.key");
        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains(
                        "This database was set up with an encryption key, and Postfly has none:"
                                + " POSTFLY_ENCRYPTION_KEY is not set, and there is no "
                                + missing
                                + ".")
                .contains("Restore " + missing + " from your backup")
                .contains("or set POSTFLY_ENCRYPTION_KEY to the original key");
        assertThat(empty).as("no new key file, and no folder for one").doesNotExist();
        assertThat(file).as("the first folder still has its key").isRegularFile();
    }

    @Test
    void startIsRefusedWithAnotherKeyInTheEnvironment(CapturedOutput output) {
        start(KEY, folder).close();

        assertThatThrownBy(() -> start(OTHER_KEY, folder))
                .rootCause()
                .isInstanceOf(InvalidEncryptionKeyException.class);

        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains(
                        "The encryption key does not match the one that this database was set up"
                                + " with. It comes from POSTFLY_ENCRYPTION_KEY.")
                .contains("Set POSTFLY_ENCRYPTION_KEY to the original key.")
                .doesNotContain(KEY)
                .doesNotContain(OTHER_KEY);
    }

    @Test
    void keyOfTheEnvironmentSetsADatabaseUpAndIsNotWrittenDown(CapturedOutput output) {
        ConfigurableApplicationContext postfly = start(KEY, folder);

        assertThat(postfly.isRunning()).isTrue();
        assertThat(checkOf(postfly))
                .isEqualTo("465d41b554ea9f1edf2802fda86821a108451a030f5fc5a62fb2d834d0ac0ca5");
        assertThat(folder).as("nothing is written, and no folder is created").doesNotExist();
        assertThat(output).doesNotContain(MADE_A_KEY).doesNotContain(KEY);
    }

    /** Starts Postfly on the database of this test. */
    private ConfigurableApplicationContext start(String key, Path dataFolder) {
        Map<String, Object> settings = SecondPostfly.settings(database);
        settings.put(
                "POSTFLY_DATABASE_URL",
                database.getJdbcUrl().replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + name));
        settings.put("POSTFLY_DATA_DIR", dataFolder.toString());
        ConfigurableApplicationContext postfly =
                new SpringApplicationBuilder(PostflyApplication.class)
                        .properties(settings)
                        // As an argument, because the key that the tests run with is set in a
                        // file, and a file wins over the settings above.
                        .run("--postfly.encryption-key=" + key);
        started.add(postfly);
        return postfly;
    }

    private static String checkOf(ConfigurableApplicationContext postfly) {
        return postfly.getBean(JdbcClient.class)
                .sql("SELECT value FROM instance_settings WHERE name = 'encryption_key_check'")
                .query(String.class)
                .single();
    }
}
