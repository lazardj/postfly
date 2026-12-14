package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Keeps the part of {@code docs/configuration.md} about the admin account honest: what it names and
 * shows must be what the code reads and accepts.
 */
class AdminDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void everySettingIsInTheTable() {
        assertThat(guide)
                .contains("\n| `" + AdminSettings.EMAIL + "` | none |")
                .contains("\n| `" + AdminSettings.PASSWORD + "` | none |")
                .contains("\n| `" + AdminSettings.PASSWORD_RESET + "` | `false` |");
    }

    @Test
    void lengthOfAPasswordIsTheOneOfTheCode() {
        assertThat(guide)
                .contains(
                        "The password has %d to %d characters."
                                .formatted(PasswordRules.MIN_LENGTH, PasswordRules.MAX_LENGTH));
    }

    @Test
    void exampleIsAccepted() {
        String email = example(AdminSettings.EMAIL);
        String password = example(AdminSettings.PASSWORD);

        assertThat(password).as("in single quotes, as the guide tells").matches("'.+'");
        assertThatCode(() ->
                        new AdminSettings(
                                email, password.substring(1, password.length() - 1), true))
                .doesNotThrowAnyException();
    }

    @Test
    void hashIsTheOneThatTheGuideNames() {
        assertThat(guide).contains("only an Argon2id hash of it");
        assertThat(new PasswordHasher().encode("correct horse battery staple"))
                .startsWith("{argon2}$argon2id$");
    }

    /** The plan asks for this warning: the setup is open to whoever comes first. */
    @Test
    void guideWarnsThatANewInstanceWithoutTheVariablesCanBeClaimed() {
        assertThat(guide)
                .contains("### Without the two variables")
                .contains("**Anyone who can reach a new instance can do that.**")
                .contains("set the two variables\ninstead");
    }

    private String example(String variable) {
        Matcher example =
                Pattern.compile("^" + variable + "=(.+)$", Pattern.MULTILINE).matcher(guide);
        assertThat(example.find()).as("an example of " + variable).isTrue();
        return example.group(1);
    }
}
