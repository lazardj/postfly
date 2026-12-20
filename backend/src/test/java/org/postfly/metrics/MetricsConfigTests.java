package org.postfly.metrics;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

/** The setting of the token of the metrics, as the application reads it when it starts. */
@ExtendWith(OutputCaptureExtension.class)
class MetricsConfigTests {

    private static final String TOKEN = "c41d8e2f9a7b3c6e0d5f1a8b2e7c4d9f";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(MetricsConfig.class);

    @Test
    void tokenThatIsSetOpensTheMetricsAndIsNotLogged(CapturedOutput output) {
        runner.withPropertyValues(MetricsToken.VARIABLE + "=" + TOKEN)
                .run(context -> {
                    MetricsToken token = context.getBean(MetricsToken.class);
                    assertThat(token.opens("Bearer " + TOKEN)).isTrue();
                });

        assertThat(output)
                .contains(
                        "Metrics: /actuator/prometheus is open to the token of"
                                + " POSTFLY_METRICS_TOKEN")
                .doesNotContain(TOKEN);
    }

    @Test
    void withoutATokenTheMetricsAreClosed(CapturedOutput output) {
        runner.run(context -> assertThat(context.getBean(MetricsToken.class).isSet()).isFalse());

        assertThat(output)
                .contains(
                        "Metrics: /actuator/prometheus is closed, because POSTFLY_METRICS_TOKEN"
                                + " is not set");
    }

    @Test
    void tokenThatCannotBeUsedStopsTheStartWithoutBeingRepeated(CapturedOutput output) {
        String tooShort = "short-token-of-the-test";

        runner.withPropertyValues(MetricsToken.VARIABLE + "=" + tooShort)
                .run(context -> {
                    assertThat(context).hasFailed();
                    Throwable failure = context.getStartupFailure();
                    while (!(failure instanceof InvalidMetricsTokenException)) {
                        failure = failure.getCause();
                    }
                    FailureAnalysis analysis =
                            new InvalidMetricsTokenFailureAnalyzer()
                                    .analyze((InvalidMetricsTokenException) failure);
                    assertThat(analysis.getDescription())
                            .isEqualTo("POSTFLY_METRICS_TOKEN must have at least 32 characters.");
                    assertThat(analysis.getAction())
                            .isEqualTo(
                                    "Set POSTFLY_METRICS_TOKEN to a random text of 32 characters"
                                            + " or more, such as the output of `openssl rand -hex"
                                            + " 32`, or leave it out to keep the metrics closed.");
                });

        assertThat(output).doesNotContain(tooShort);
    }

    /**
     * Through {@code application.yml}, Spring would replace a placeholder in the token, or stop the
     * start with a message that shows the token.
     */
    @ParameterizedTest
    @ValueSource(strings = {"${nope}", "${nope:x}", "#{1+1}", "${user.home}"})
    void tokenIsTakenAsItIsWhateverItHas(String part) {
        String token = "a1" + part + TOKEN;

        runner.withPropertyValues(MetricsToken.VARIABLE + "=" + token)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    MetricsToken taken = context.getBean(MetricsToken.class);
                    assertThat(taken.opens("Bearer " + token)).isTrue();
                });
    }

    @Test
    void applicationYmlDoesNotHaveTheToken() throws IOException {
        String settings = new ClassPathResource("application.yml").getContentAsString(UTF_8);

        assertThat(settings).doesNotContain("${" + MetricsToken.VARIABLE);
        assertThat(applicationYml().getProperty("postfly.metrics.token")).isNull();
    }

    @Test
    void analyzerIsRegistered() {
        var analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidMetricsTokenFailureAnalyzer.class);
    }

    private static MockEnvironment applicationYml() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return environment;
    }
}
