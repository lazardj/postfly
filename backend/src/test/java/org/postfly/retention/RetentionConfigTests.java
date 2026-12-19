package org.postfly.retention;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/** The settings of how long events are kept, and the job as the application starts it. */
class RetentionConfigTests {

    private static final String DAYS_MESSAGE = "POSTFLY_RETENTION_DAYS must be a whole number";
    private static final String TIME_MESSAGE =
            "POSTFLY_RETENTION_TIME must be a time of day in UTC, in hours and minutes, such as"
                    + " 03:00.";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    // As Spring Boot sets an application up: it is what reads "30s" as a time.
                    .withInitializer(context ->
                            context.getBeanFactory()
                                    .setConversionService(
                                            ApplicationConversionService.getSharedInstance()))
                    .withUserConfiguration(RetentionConfig.class)
                    // Never asked: at noon by this clock, the job waits for three in the morning.
                    .withBean(Retention.class, () -> new Retention(null, null, null, null))
                    .withBean(
                            Clock.class,
                            () ->
                                    Clock.fixed(
                                            Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC));

    @Test
    void jobRunsWithTheApplicationOnAnInstanceThatSendsDeliveries() {
        RetentionJob[] job = new RetentionJob[1];

        runner.run(context -> {
            job[0] = context.getBean(RetentionJob.class);

            assertThat(job[0].isRunning()).isTrue();
            assertThat(job[0].settings()).isEqualTo(new RetentionSettings(90, LocalTime.of(3, 0)));
        });

        assertThat(job[0].isRunning()).isFalse();
    }

    @Test
    void instanceThatSendsNoDeliveriesDeletesNoEvents() {
        runner.withPropertyValues("postfly.worker.enabled=false")
                .run(context ->
                        assertThat(context)
                                .hasNotFailed()
                                .doesNotHaveBean(RetentionJob.class)
                                .hasSingleBean(RetentionSettings.class));
    }

    @Test
    void settingsReachTheJob() {
        runner.withPropertyValues("postfly.retention.days=7", "postfly.retention.time=23:45")
                .run(context ->
                        assertThat(context.getBean(RetentionJob.class).settings())
                                .isEqualTo(new RetentionSettings(7, LocalTime.of(23, 45))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"3:05", "03:05"})
    void hourCanBeWrittenWithOneDigitOrTwo(String time) {
        runner.withPropertyValues("postfly.retention.time=" + time)
                .run(context ->
                        assertThat(context.getBean(RetentionSettings.class).time())
                                .isEqualTo(LocalTime.of(3, 5)));
    }

    @ParameterizedTest
    @ValueSource(strings = {" 03:05", "03:05 ", "\t3:05\n"})
    void spaceAroundTheTimeIsLeftOut(String time) {
        // As a variable gives it: withPropertyValues would take the space off itself.
        runner.withInitializer(context ->
                        context.getEnvironment()
                                .getPropertySources()
                                .addFirst(
                                        new MapPropertySource(
                                                "variables",
                                                Map.of("postfly.retention.time", time))))
                .run(context ->
                        assertThat(context.getBean(RetentionSettings.class).time())
                                .isEqualTo(LocalTime.of(3, 5)));
    }

    @Test
    void eventsCanBeKeptForOneDay() {
        runner.withPropertyValues("postfly.retention.days=1")
                .run(context ->
                        assertThat(context.getBean(RetentionSettings.class).days()).isOne());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void startupFailsWhenEventsWouldBeKeptForNoDay(int days) {
        runner.withPropertyValues("postfly.retention.days=" + days)
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidRetentionSettingException.class)
                                .hasMessage(DAYS_MESSAGE + ", 1 or more. It is " + days + "."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"24:00", "3pm", "03:00:00", "03:60", "0300", ""})
    void startupFailsWithATimeThatIsNoTimeOfDay(String time) {
        runner.withPropertyValues("postfly.retention.time=" + time)
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidRetentionSettingException.class)
                                .hasMessage(TIME_MESSAGE));
    }

    /** Every instance says how long events are kept, also one that does not delete them. */
    @Test
    void settingsAreCheckedAlsoOnAnInstanceThatSendsNoDeliveries() {
        runner.withPropertyValues("postfly.worker.enabled=false", "postfly.retention.days=0")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidRetentionSettingException.class));
    }

    @Test
    void failureSaysWhatToSetForTheDays() {
        FailureAnalysis analysis = analysisOf(() -> new RetentionSettings(0, LocalTime.of(3, 0)));

        assertThat(analysis.getDescription())
                .isEqualTo("POSTFLY_RETENTION_DAYS must be a whole number, 1 or more. It is 0.");
        assertThat(analysis.getAction())
                .isEqualTo(
                        "Set POSTFLY_RETENTION_DAYS to 1 or more, or leave it out to use the"
                                + " default. To keep events for long, set a large number, such as"
                                + " 3650 for ten years.");
    }

    @Test
    void failureSaysWhatToSetForTheTime() {
        FailureAnalysis analysis = analysisOf(() -> RetentionSettings.of(30, "noon"));

        assertThat(analysis.getDescription()).isEqualTo(TIME_MESSAGE);
        assertThat(analysis.getAction())
                .isEqualTo(
                        "Set POSTFLY_RETENTION_TIME to a time such as 03:00, or leave it out to"
                                + " use the default.");
    }

    /** The beans read the properties; {@code application.yml} fills them from the variables. */
    @Test
    void settingsComeFromTheEnvironmentVariablesThatTheDocumentationNames() throws IOException {
        MockEnvironment environment =
                applicationYml()
                        .withProperty("POSTFLY_RETENTION_DAYS", "7")
                        .withProperty("POSTFLY_RETENTION_TIME", "04:30");

        assertThat(environment.getProperty("postfly.retention.days")).isEqualTo("7");
        assertThat(environment.getProperty("postfly.retention.time")).isEqualTo("04:30");
    }

    @Test
    void withoutTheVariablesTheDefaultsOfTheDocumentationApply() throws IOException {
        MockEnvironment environment = applicationYml();

        assertThat(environment.getProperty("postfly.retention.days")).isEqualTo("90");
        assertThat(environment.getProperty("postfly.retention.time")).isEqualTo("03:00");
    }

    private static MockEnvironment applicationYml() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return environment;
    }

    private static FailureAnalysis analysisOf(Runnable failing) {
        try {
            failing.run();
        } catch (InvalidRetentionSettingException e) {
            return new InvalidRetentionSettingFailureAnalyzer().analyze(e);
        }
        throw new AssertionError("The setting was taken");
    }
}
