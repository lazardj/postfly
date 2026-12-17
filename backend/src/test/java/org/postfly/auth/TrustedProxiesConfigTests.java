package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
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
class TrustedProxiesConfigTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(TrustedProxiesConfig.class);

    @Test
    void withoutTheSettingNobodyIsBelieved(CapturedOutput output) {
        runner.run(context -> {
            TrustedProxies proxies = context.getBean(TrustedProxies.class);

            assertThat(proxies.isEmpty()).isTrue();
            assertThat(proxies.has("127.0.0.1")).isFalse();
            assertThat(proxies.has("10.0.0.5")).isFalse();
            assertThat(output.getOut())
                    .contains(
                            "Reverse proxies: X-Forwarded-For and X-Forwarded-Proto are believed"
                                    + " from nobody, because none is set");
        });
    }

    @Test
    void proxiesAreTakenFromTheSetting(CapturedOutput output) {
        runner.withPropertyValues("postfly.trusted-proxies=127.0.0.1, 172.16.0.0/12")
                .run(context -> {
                    TrustedProxies proxies = context.getBean(TrustedProxies.class);

                    assertThat(proxies.isEmpty()).isFalse();
                    assertThat(proxies.has("127.0.0.1")).isTrue();
                    assertThat(proxies.has("172.20.0.3")).isTrue();
                    assertThat(proxies.has("203.0.113.9")).isFalse();
                    assertThat(output.getOut())
                            .contains(
                                    "Reverse proxies: X-Forwarded-For and X-Forwarded-Proto are"
                                            + " believed from the ones that are set")
                            .as("the list itself is not logged")
                            .doesNotContain("172.16.0.0")
                            .doesNotContain("127.0.0.1");
                });
    }

    @Test
    void startupFailsWithAListThatCannotBeUsed() {
        runner.withPropertyValues("postfly.trusted-proxies=127.0.0.1, caddy, 10.0.0.0/33")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidTrustedProxiesException.class)
                                .hasMessage(
                                        "POSTFLY_TRUSTED_PROXIES has an entry that cannot be"
                                                + " used: \"caddy\"."));
    }

    @Test
    void startupFailureSaysHowToWriteTheList() {
        runner.withPropertyValues("postfly.trusted-proxies=10.0.0.0/33")
                .run(context -> {
                    FailureAnalysis analysis =
                            new InvalidTrustedProxiesFailureAnalyzer()
                                    .analyze(context.getStartupFailure());

                    assertThat(analysis.getDescription())
                            .isEqualTo(
                                    "POSTFLY_TRUSTED_PROXIES has an entry that cannot be used:"
                                            + " \"10.0.0.0/33\".");
                    assertThat(analysis.getAction())
                            .isEqualTo(
                                    """
                                    Set POSTFLY_TRUSTED_PROXIES to the addresses of the reverse \
                                    proxies in front of Postfly, with commas between them, or \
                                    leave it empty if Postfly is reached directly. An entry is \
                                    one of:

                                        127.0.0.1         an IP address
                                        172.16.0.0/12     a block of IP addresses
                                        fd00::/8          the same, for IPv6

                                    A host name cannot be used: Postfly goes by the address that \
                                    a request comes from.\
                                    """);
                });
    }

    /** What the message shows as an entry must be one. */
    @Test
    void everyEntryThatTheStartupFailureShowsIsAccepted() {
        runner.withPropertyValues("postfly.trusted-proxies=caddy")
                .run(context -> {
                    String action =
                            new InvalidTrustedProxiesFailureAnalyzer()
                                    .analyze(context.getStartupFailure())
                                    .getAction();
                    List<String> shown =
                            action.lines()
                                    .filter(line -> line.startsWith("    "))
                                    .map(line -> line.strip().split(" ")[0])
                                    .toList();

                    assertThat(shown).hasSize(3);
                    for (String entry : shown) {
                        assertThat(TrustedProxies.parse(entry).isEmpty()).as(entry).isFalse();
                    }
                });
    }

    /** The bean reads the property; {@code application.yml} fills it from the variable. */
    @Test
    void settingComesFromTheEnvironmentVariableThatTheDocumentationNames() throws IOException {
        MockEnvironment environment =
                new MockEnvironment().withProperty("POSTFLY_TRUSTED_PROXIES", "127.0.0.1,::1");
        addApplicationYmlTo(environment);

        assertThat(environment.getProperty("postfly.trusted-proxies")).isEqualTo("127.0.0.1,::1");
    }

    @Test
    void withoutTheVariableTheSettingIsEmpty() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        addApplicationYmlTo(environment);

        assertThat(environment.getProperty("postfly.trusted-proxies")).isEmpty();
    }

    /**
     * The server would otherwise read the headers itself where Spring Boot finds a cloud platform.
     * {@code TrustedProxyTests} shows what it does to a request then.
     */
    @Test
    void serversOwnWayOfReadingTheHeadersIsOff() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        addApplicationYmlTo(environment);

        assertThat(environment.getProperty("server.forward-headers-strategy")).isEqualTo("none");
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers)
                .hasAtLeastOneElementOfType(InvalidTrustedProxiesFailureAnalyzer.class);
    }

    private static void addApplicationYmlTo(MockEnvironment environment) throws IOException {
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
    }
}
