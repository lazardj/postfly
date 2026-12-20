package org.postfly.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

/** The setting of the form of the log, as Postfly reads it when it starts. */
@ExtendWith(OutputCaptureExtension.class)
class LogFormatTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(LogConfig.class);

    // The values

    @ParameterizedTest
    @CsvSource(
            value = {"text,TEXT", "json,JSON", "' json ',JSON", "'',TEXT"},
            ignoreLeadingAndTrailingWhitespace = false)
    void formsOfTheLogAreTaken(String setting, LogFormat format) {
        assertThat(LogFormat.parse(setting)).isEqualTo(format);
    }

    @ParameterizedTest
    @NullSource
    void withoutAValueTheLogIsText(String setting) {
        assertThat(LogFormat.parse(setting)).isEqualTo(LogFormat.TEXT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"JSON", "Text", "ecs", "logstash", "jsonl", "text,json", "xml-secret"})
    void anythingElseIsRefusedWithoutBeingRepeated(String setting) {
        assertThatThrownBy(() -> LogFormat.parse(setting))
                .isInstanceOf(InvalidLogFormatException.class)
                .hasMessage("POSTFLY_LOG_FORMAT must be text or json.");
    }

    // Before the log starts

    @Test
    void jsonTurnsOnTheEcsFormatOfSpringBoot() throws IOException {
        MockEnvironment environment = applicationYml();
        environment.getPropertySources().addFirst(variable("json"));

        postProcess(environment);

        assertThat(environment.getProperty(LogFormatPostProcessor.CONSOLE_FORMAT)).isEqualTo("ecs");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "", "JSON", "xml"})
    void anythingElseLeavesTheLogAsText(String setting) throws IOException {
        MockEnvironment environment = applicationYml();
        environment.getPropertySources().addFirst(variable(setting));

        postProcess(environment);

        assertThat(environment.getProperty(LogFormatPostProcessor.CONSOLE_FORMAT)).isNull();
    }

    @Test
    void withoutTheVariableTheLogIsText() throws IOException {
        MockEnvironment environment = applicationYml();

        postProcess(environment);

        assertThat(environment.getProperty(LogFormat.PROPERTY)).isEqualTo("text");
        assertThat(environment.getProperty(LogFormatPostProcessor.CONSOLE_FORMAT)).isNull();
    }

    /** POSTFLY_LOG_FORMAT is the one setting of the form of the log that the guide names. */
    @Test
    void jsonWinsOverTheSettingOfSpringBoot() throws IOException {
        MockEnvironment environment = applicationYml();
        environment.setProperty(LogFormatPostProcessor.CONSOLE_FORMAT, "logstash");
        environment.getPropertySources().addFirst(variable("json"));

        postProcess(environment);

        assertThat(environment.getProperty(LogFormatPostProcessor.CONSOLE_FORMAT)).isEqualTo("ecs");
    }

    /** After application.yml is read, which turns the variable into the property. */
    @Test
    void postProcessorRunsAfterTheSettingsAreRead() {
        assertThat(new LogFormatPostProcessor().getOrder())
                .isGreaterThan(ConfigDataEnvironmentPostProcessor.ORDER);
    }

    // When the beans are made

    @ParameterizedTest
    @CsvSource({"text, TEXT", "json, JSON"})
    void instanceStartsWithAFormOfTheLog(String setting, LogFormat format) {
        runner.withPropertyValues(LogFormat.PROPERTY + "=" + setting)
                .run(context -> assertThat(context.getBean(LogFormat.class)).isEqualTo(format));
    }

    @Test
    void instanceStartsWithTextWithoutTheSetting() {
        runner.run(
                context -> assertThat(context.getBean(LogFormat.class)).isEqualTo(LogFormat.TEXT));
    }

    @Test
    void anythingElseStopsTheStartAndSaysWhatToSet(CapturedOutput output) {
        runner.withPropertyValues(LogFormat.PROPERTY + "=xml-secret")
                .run(context -> {
                    assertThat(context).hasFailed();
                    Throwable failure = context.getStartupFailure();
                    while (!(failure instanceof InvalidLogFormatException)) {
                        failure = failure.getCause();
                    }
                    FailureAnalysis analysis =
                            new InvalidLogFormatFailureAnalyzer()
                                    .analyze((InvalidLogFormatException) failure);
                    assertThat(analysis.getDescription())
                            .isEqualTo("POSTFLY_LOG_FORMAT must be text or json.");
                    assertThat(analysis.getAction())
                            .isEqualTo(
                                    "Set POSTFLY_LOG_FORMAT to json for a log with a JSON object"
                                            + " on each line, or leave it out for a log of text.");
                });

        assertThat(output).doesNotContain("xml-secret");
    }

    @Test
    void postProcessorAndAnalyzerAreRegistered() {
        SpringFactoriesLoader factories = SpringFactoriesLoader.forDefaultResourceLocation();

        // Spring Boot's own post processors need what only an application gives them.
        assertThat(factories.load(EnvironmentPostProcessor.class, (type, name, failure) -> {}))
                .hasAtLeastOneElementOfType(LogFormatPostProcessor.class);
        assertThat(factories.load(FailureAnalyzer.class, (type, name, failure) -> {}))
                .hasAtLeastOneElementOfType(InvalidLogFormatFailureAnalyzer.class);
    }

    private static void postProcess(MockEnvironment environment) {
        new LogFormatPostProcessor().postProcessEnvironment(environment, new SpringApplication());
    }

    /** {@value LogFormat#VARIABLE}, as the environment of the process has it. */
    private static MapPropertySource variable(String value) {
        return new MapPropertySource("systemEnvironment", Map.of(LogFormat.VARIABLE, value));
    }

    private static MockEnvironment applicationYml() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return environment;
    }
}
