package org.postfly.instance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

class InstanceConfigTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(InstanceConfig.class);

    @Test
    void addressIsTakenFromTheSetting() {
        runner.withPropertyValues("postfly.public-url=https://postfly.example.test/")
                .run(context ->
                        assertThat(context.getBean(PublicUrl.class).value())
                                .isEqualTo("https://postfly.example.test"));
    }

    /** As someone has it who starts Postfly on their own machine and sets nothing. */
    @Test
    void withoutTheVariableTheAddressIsTheOneOfAStartOnThisMachine() throws IOException {
        MockEnvironment nothingSet = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(nothingSet.getPropertySources()::addLast);

        String setting = nothingSet.getProperty("postfly.public-url");

        assertThat(setting).isEqualTo("http://localhost:8080");
        assertThat(PublicUrl.parse(setting).value()).isEqualTo("http://localhost:8080");
    }

    @Test
    void variableIsTheOneThatTheSettingsFileReads() throws IOException {
        MockEnvironment set =
                new MockEnvironment()
                        .withProperty(PublicUrl.VARIABLE, "https://postfly.example.test");
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(set.getPropertySources()::addLast);

        assertThat(set.getProperty("postfly.public-url")).isEqualTo("https://postfly.example.test");
    }

    @Test
    void startupFailsWithAnAddressThatCannotBeUsed() {
        runner.withPropertyValues("postfly.public-url=postfly.example.test")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidPublicUrlException.class)
                                .hasMessage(
                                        "POSTFLY_PUBLIC_URL does not start with http:// or"
                                                + " https://."));
    }

    /** A variable that is set to nothing is not one that is left out. */
    @Test
    void startupFailsWithAnAddressOfNothing() {
        runner.withPropertyValues("postfly.public-url=")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidPublicUrlException.class)
                                .hasMessage("POSTFLY_PUBLIC_URL is empty."));
    }

    @Test
    void startupFailureSaysHowToWriteTheAddress() {
        runner.withPropertyValues("postfly.public-url=https://admin:s3cret@postfly.example.test")
                .run(context -> {
                    FailureAnalysis analysis =
                            new InvalidPublicUrlFailureAnalyzer()
                                    .analyze(context.getStartupFailure());

                    assertThat(analysis.getDescription())
                            .isEqualTo("POSTFLY_PUBLIC_URL has a user name or a password in it.");
                    assertThat(analysis.getAction())
                            .isEqualTo(
                                    """
                                    Set POSTFLY_PUBLIC_URL to the address at which Postfly is \
                                    reached from outside, for example:

                                        POSTFLY_PUBLIC_URL=https://postfly.example.com

                                    It starts with http:// or https://, and it has no user name, \
                                    no password, no query string and no fragment. Leave the \
                                    variable out if Postfly is reached at http://localhost:8080.\
                                    """);
                    assertThat(analysis.getDescription() + analysis.getAction())
                            .doesNotContain("s3cret");
                });
    }

    /** What the message shows as an address must be one, and so must the one that it names. */
    @Test
    void everyAddressThatTheStartupFailureShowsIsAccepted() {
        runner.withPropertyValues("postfly.public-url=nothing")
                .run(context -> {
                    String action =
                            new InvalidPublicUrlFailureAnalyzer()
                                    .analyze(context.getStartupFailure())
                                    .getAction();
                    String example =
                            action.lines()
                                    .map(String::strip)
                                    .filter(line -> line.startsWith(PublicUrl.VARIABLE + "="))
                                    .findFirst()
                                    .orElseThrow()
                                    .substring(PublicUrl.VARIABLE.length() + 1);

                    assertThat(PublicUrl.parse(example).value()).isEqualTo(example);
                    assertThat(action).endsWith("reached at http://localhost:8080.");
                    assertThat(PublicUrl.parse("http://localhost:8080").value())
                            .isEqualTo("http://localhost:8080");
                });
    }

    @Test
    void analyzerIsRegistered() {
        var analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidPublicUrlFailureAnalyzer.class);
    }
}
