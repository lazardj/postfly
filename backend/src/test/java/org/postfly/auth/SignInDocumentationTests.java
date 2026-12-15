package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.persistence.Table;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.common.ApiBodyLimitFilter;

/**
 * Keeps the part of {@code docs/configuration.md} about signing in honest: the numbers it names
 * must be the ones of the code.
 */
class SignInDocumentationTests {

    private static final Path GUIDE = Path.of("..", "docs", "configuration.md");

    private String guide;

    @BeforeEach
    void readTheGuide() throws IOException {
        // The file is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.exists(GUIDE), "docs/configuration.md is not next to the backend folder");
        guide = Files.readString(GUIDE);
    }

    @Test
    void timesOfASignInAreTheOnesOfTheCode() {
        assertThat(guide)
                .contains("A sign-in lasts %d\ndays.".formatted(Sessions.LIFETIME.toDays()))
                .contains(
                        "if nobody uses it for %d days".formatted(Sessions.MAY_GO_UNUSED.toDays()));
    }

    @Test
    void limitsOnFailedSignInsAreTheOnesOfTheCode() {
        long minutes = SignInAttempts.WINDOW.toMinutes();

        assertThat(guide)
                .contains("failed in the last %d minutes:".formatted(minutes))
                .contains("- After %d from one address,".formatted(SignInAttempts.PER_ADDRESS))
                .contains("- After %d for one email address,".formatted(SignInAttempts.PER_EMAIL))
                .contains("A failed sign-in counts for %d minutes".formatted(minutes))
                .contains(
                        "everyone shares the %d sign-ins of that one address"
                                .formatted(SignInAttempts.PER_ADDRESS));
    }

    @Test
    void tableThatTheGuideEmptiesIsTheOneOfTheAttempts() {
        String table = SignInAttempt.class.getAnnotation(Table.class).name();

        assertThat(guide).contains("psql -U postfly -c \"DELETE FROM " + table + "\"");
    }

    @Test
    void largestBodyOfTheApiIsTheOneOfTheCode() {
        assertThat(ApiBodyLimitFilter.MAX_BYTES).isEqualTo(1024 * 1024);
        assertThat(guide).contains("can have a body of up to 1 MiB, and that limit is fixed.");
    }
}
