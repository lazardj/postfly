package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Keeps what the guides say about the encryption key honest: the names and the defaults are those
 * of the code. {@link EncryptionKeysTests} runs the command of the guide.
 */
class EncryptionKeyDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");
    private static final Path CONTRIBUTING = Path.of("..", "CONTRIBUTING.md");
    private static final String HEADING = "## Encryption key";

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void settingsAreInTheTableOfSettingsWithWhatTheyAreByThemselves() throws IOException {
        MockEnvironment nothingSet = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(nothingSet.getPropertySources()::addLast);

        assertThat(nothingSet.getProperty("postfly.encryption-key")).isEmpty();
        assertThat(guide).contains("\n| `" + EncryptionKey.VARIABLE + "` | none | ");
        assertThat(nothingSet.getProperty("postfly.data-dir")).isEqualTo("./data");
        assertThat(guide)
                .contains("\n| `POSTFLY_DATA_DIR` | `./data`, and `/data` in the image | ");
    }

    @Test
    void guideNamesTheFileAndTheFolderAsTheCodeHasThem() {
        assertThat(KeyFile.NAME).isEqualTo("encryption.key");
        assertThat(section())
                .contains("keeps it in the file `" + KeyFile.NAME + "` of its data folder")
                .contains("**The file `" + KeyFile.NAME + "` in the data folder.**")
                .contains("`POSTFLY_DATA_DIR` names the folder")
                .contains("it is `data` in the folder that Postfly is started in");
    }

    /** {@link EncryptionKeysTests} has the cases that show this order. */
    @Test
    void guideHasTheThreePlacesOfAKeyInTheOrderInWhichPostflyLooks() {
        String section = section();
        int variable = section.indexOf("1. **`" + EncryptionKey.VARIABLE + "`.**");
        int file = section.indexOf("2. **The file `" + KeyFile.NAME + "` in the data folder.**");
        int made = section.indexOf("3. **A new key**, for a database that was never set up");

        assertThat(variable).isPositive();
        assertThat(file).isGreaterThan(variable);
        assertThat(made).isGreaterThan(file);
    }

    @Test
    void guideSaysWhatAKeyIsAsTheRefusalOfAWrongOneDoes() {
        assertThat(section())
                .contains("the Base64 form of 32 random bytes")
                .contains("`openssl rand -base64 32`");
    }

    @Test
    void guideNamesTheRowOfTheCheck() {
        assertThat(section())
                .contains("the HMAC-SHA256 of a fixed text with the key")
                .contains("DELETE FROM instance_settings WHERE name = '" + KeyCheck.NAME + "'");
    }

    /** {@code DeployFilesTests} holds the folder and the name of the service to the image. */
    @Test
    void guideCopiesTheKeyFileOutOfTheVolumeOfTheComposeFile() {
        assertThat(section())
                .contains(
                        "\n  docker compose -f deploy/compose.yml cp postfly:/data/"
                                + KeyFile.NAME
                                + " "
                                + KeyFile.NAME
                                + "\n");
    }

    @Test
    void contributingGuideNamesTheKeyFileOfABackendThatIsStartedInItsFolder() throws IOException {
        assumeTrue(Files.exists(CONTRIBUTING), "CONTRIBUTING.md is not next to the backend folder");

        assertThat(Files.readString(CONTRIBUTING))
                .contains("keeps it\nin `backend/data/" + KeyFile.NAME + "`.");
    }

    /** The part of the guide about the key, with the parts below it. */
    private String section() {
        int start = guide.indexOf("\n" + HEADING + "\n");
        assertThat(start).as("the guide has the section " + HEADING).isNotNegative();
        int end = guide.indexOf("\n## ", start + 1);
        return end < 0 ? guide.substring(start) : guide.substring(start, end);
    }
}
