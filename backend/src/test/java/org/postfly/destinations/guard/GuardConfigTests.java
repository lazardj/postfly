package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.postfly.destinations.guard.DestinationGuard.Verdict;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

@ExtendWith(OutputCaptureExtension.class)
class GuardConfigTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(GuardConfig.class);

    @Test
    void withoutSettingsPrivateDestinationsAreAllowedAndThereIsNoAllowlist(CapturedOutput output) {
        runner.run(context -> {
            DestinationGuard guard = context.getBean(DestinationGuard.class);

            assertThat(guard.check("127.0.0.1")).isInstanceOf(Verdict.Allowed.class);
            assertThat(guard.check("10.0.0.5")).isInstanceOf(Verdict.Allowed.class);
            assertThat(guard.check("93.184.216.34")).isInstanceOf(Verdict.Allowed.class);
            assertThat(guard.check("169.254.169.254")).isInstanceOf(Verdict.Blocked.class);
            assertThat(output.getOut())
                    .contains(
                            "Destinations: private network addresses are allowed, no allowlist"
                                    + " is set");
        });
    }

    @Test
    void privateDestinationsCanBeBlocked(CapturedOutput output) {
        runner.withPropertyValues("postfly.destinations.allow-private=false")
                .run(context -> {
                    DestinationGuard guard = context.getBean(DestinationGuard.class);

                    assertThat(guard.check("127.0.0.1")).isInstanceOf(Verdict.Blocked.class);
                    assertThat(guard.check("93.184.216.34")).isInstanceOf(Verdict.Allowed.class);
                    assertThat(output.getOut())
                            .contains("private network addresses are blocked, no allowlist is set");
                });
    }

    @Test
    void allowlistIsTakenFromTheSettings(CapturedOutput output) {
        runner.withPropertyValues("postfly.destinations.allowlist=10.20.0.0/16, 192.0.2.7")
                .run(context -> {
                    DestinationGuard guard = context.getBean(DestinationGuard.class);

                    assertThat(guard.check("10.20.3.4")).isInstanceOf(Verdict.Allowed.class);
                    assertThat(guard.check("192.0.2.7")).isInstanceOf(Verdict.Allowed.class);
                    assertThat(guard.check("93.184.216.34")).isInstanceOf(Verdict.Blocked.class);
                    assertThat(output.getOut())
                            .contains("limited to the allowlist")
                            .as("the list itself is not logged")
                            .doesNotContain("10.20.0.0");
                });
    }

    @Test
    void startupFailsWithAnAllowlistThatCannotBeUsed() {
        runner.withPropertyValues("postfly.destinations.allowlist=hooks.example.com, 10.0.0.0/33")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidAllowlistException.class)
                                .hasMessage(
                                        "POSTFLY_DESTINATIONS_ALLOWLIST has an entry that cannot"
                                                + " be used: \"10.0.0.0/33\"."));
    }

    @Test
    void startupFailureSaysHowToWriteTheList() {
        runner.withPropertyValues("postfly.destinations.allowlist=https://hooks.example.com")
                .run(context -> {
                    FailureAnalysis analysis =
                            new InvalidAllowlistFailureAnalyzer()
                                    .analyze(context.getStartupFailure());

                    assertThat(analysis.getDescription())
                            .isEqualTo(
                                    "POSTFLY_DESTINATIONS_ALLOWLIST has an entry that cannot be"
                                            + " used: \"https://hooks.example.com\".");
                    assertThat(analysis.getAction())
                            .contains("Set POSTFLY_DESTINATIONS_ALLOWLIST")
                            .contains("*.example.com")
                            .contains("10.20.0.0/16");
                });
    }

    @Test
    void startupFailsWhenAllowPrivateIsNeitherTrueNorFalse() {
        runner.withPropertyValues("postfly.destinations.allow-private=maybe")
                .run(context -> assertThat(context).hasFailed());
    }

    /** The bean reads the properties; {@code application.yml} fills them from the variables. */
    @Test
    void settingsComeFromTheEnvironmentVariablesThatTheDocumentationNames() throws IOException {
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty("POSTFLY_DESTINATIONS_ALLOW_PRIVATE", "false")
                        .withProperty("POSTFLY_DESTINATIONS_ALLOWLIST", "hooks.example.com");
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);

        assertThat(environment.getProperty("postfly.destinations.allow-private"))
                .isEqualTo("false");
        assertThat(environment.getProperty("postfly.destinations.allowlist"))
                .isEqualTo("hooks.example.com");
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidAllowlistFailureAnalyzer.class);
    }
}
