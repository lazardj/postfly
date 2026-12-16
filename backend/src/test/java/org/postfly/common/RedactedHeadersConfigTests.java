package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
class RedactedHeadersConfigTests {

    /** The headers that Postfly hides when nothing is set, as {@code names()} gives them. */
    static final List<String> HIDDEN_BY_ITSELF =
            List.of(
                    "authorization",
                    "cookie",
                    "postfly-signature",
                    "proxy-authorization",
                    "set-cookie",
                    "stripe-signature",
                    "x-hub-signature",
                    "x-hub-signature-256");

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(RedactedHeadersConfig.class);

    @Test
    void headersAreTakenFromTheSetting(CapturedOutput output) {
        runner.withPropertyValues("postfly.redacted-headers=Cookie, X-My-Signature")
                .run(context -> {
                    RedactedHeaders redacted = context.getBean(RedactedHeaders.class);

                    assertThat(redacted.names()).containsExactly("cookie", "x-my-signature");
                    assertThat(redacted.has("Authorization")).isFalse();
                    assertThat(output.getOut())
                            .contains(
                                    "The API shows these headers of an event without their"
                                            + " values: cookie, x-my-signature");
                });
    }

    @Test
    void settingOfNothingShowsEveryValueAndSaysSoWithAWarning(CapturedOutput output) {
        runner.withPropertyValues("postfly.redacted-headers=")
                .run(context -> {
                    RedactedHeaders redacted = context.getBean(RedactedHeaders.class);

                    assertThat(redacted.isEmpty()).isTrue();
                    assertThat(output.getOut())
                            .containsPattern(
                                    "WARN .*The API shows the value of every header of an event,"
                                        + " because POSTFLY_REDACTED_HEADERS is set to nothing");
                });
    }

    /**
     * The headers that Postfly hides by itself are in {@code application.yml}. A start that does
     * not read that file must not be a start that shows every value.
     */
    @Test
    void startupFailsWithoutTheSettingAtAll() {
        runner.run(context -> assertThat(context).hasFailed());
    }

    @Test
    void startupFailsWithAnEntryThatCannotBeTheNameOfAHeader() {
        runner.withPropertyValues("postfly.redacted-headers=Cookie, Authorization: Bearer abc")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidRedactedHeadersException.class)
                                .hasMessage(
                                        "POSTFLY_REDACTED_HEADERS has an entry that cannot be"
                                                + " the name of a header."));
    }

    @Test
    void startupFailureSaysHowToWriteTheList() {
        runner.withPropertyValues("postfly.redacted-headers=Auth orization")
                .run(context -> {
                    FailureAnalysis analysis =
                            new InvalidRedactedHeadersFailureAnalyzer()
                                    .analyze(context.getStartupFailure());

                    assertThat(analysis.getDescription())
                            .isEqualTo(
                                    "POSTFLY_REDACTED_HEADERS has an entry that cannot be the name"
                                            + " of a header.");
                    assertThat(analysis.getAction())
                            .isEqualTo(
                                    """
                                    Set POSTFLY_REDACTED_HEADERS to the names of the headers \
                                    whose values the API must not show, with commas between \
                                    them, for example:
                                        POSTFLY_REDACTED_HEADERS=Authorization,Cookie,X-My-Signature
                                    Leave the variable out for the headers that Postfly hides \
                                    by itself. Set it to nothing to have every value shown.\
                                    """);
                });
    }

    /** What the message shows as a list must be one. */
    @Test
    void exampleThatTheStartupFailureShowsIsAccepted() {
        runner.withPropertyValues("postfly.redacted-headers=Auth orization")
                .run(context -> {
                    String action =
                            new InvalidRedactedHeadersFailureAnalyzer()
                                    .analyze(context.getStartupFailure())
                                    .getAction();
                    Matcher example =
                            Pattern.compile(
                                            "^ {4}POSTFLY_REDACTED_HEADERS=(.+)$",
                                            Pattern.MULTILINE)
                                    .matcher(action);

                    assertThat(example.find()).isTrue();
                    assertThat(RedactedHeaders.parse(example.group(1)).names())
                            .containsExactly("authorization", "cookie", "x-my-signature");
                });
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers)
                .hasAtLeastOneElementOfType(InvalidRedactedHeadersFailureAnalyzer.class);
    }

    // application.yml

    @Test
    void withoutTheVariableTheHeadersThatCarrySecretsAreHidden() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        addApplicationYmlTo(environment);

        RedactedHeaders redacted =
                RedactedHeaders.parse(environment.getProperty("postfly.redacted-headers"));

        assertThat(redacted.names()).isEqualTo(HIDDEN_BY_ITSELF);
        for (String name :
                List.of(
                        "Authorization",
                        "Proxy-Authorization",
                        "Cookie",
                        "Set-Cookie",
                        "X-Hub-Signature",
                        "X-Hub-Signature-256",
                        "Stripe-Signature",
                        "Postfly-Signature")) {
            assertThat(redacted.has(name)).as(name).isTrue();
        }
        assertThat(redacted.has("Content-Type")).isFalse();
        assertThat(redacted.has("User-Agent")).isFalse();
    }

    /** The bean reads the property; {@code application.yml} fills it from the variable. */
    @Test
    void settingComesFromTheEnvironmentVariableThatTheDocumentationNames() throws IOException {
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty(RedactedHeaders.VARIABLE, "Cookie,X-My-Signature");
        addApplicationYmlTo(environment);

        assertThat(environment.getProperty("postfly.redacted-headers"))
                .isEqualTo("Cookie,X-My-Signature");
    }

    /** The variable replaces the list. It does not add to it. */
    @Test
    void variableThatIsSetToNothingLeavesNoHeaderHidden() throws IOException {
        MockEnvironment environment =
                new MockEnvironment().withProperty(RedactedHeaders.VARIABLE, "");
        addApplicationYmlTo(environment);

        assertThat(environment.getProperty("postfly.redacted-headers")).isEmpty();
    }

    private static void addApplicationYmlTo(MockEnvironment environment) throws IOException {
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
    }
}
