package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.io.support.SpringFactoriesLoader;

class WorkerSettingsTests {

    private static final Duration INTERVAL = Duration.ofMillis(500);
    private static final Duration WAIT = Duration.ofSeconds(30);

    @Test
    void smallestValuesAreAccepted() {
        assertThatCode(() -> new WorkerSettings(1, Duration.ofMillis(1), Duration.ZERO))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void workerMustBeAllowedToSendAtLeastOneDeliveryAtATime(int concurrency) {
        assertThatThrownBy(() -> new WorkerSettings(concurrency, INTERVAL, WAIT))
                .isInstanceOf(InvalidWorkerSettingException.class)
                .hasMessage(
                        "POSTFLY_WORKER_CONCURRENCY must be a whole number, 1 or more. It is "
                                + concurrency
                                + ".");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -500})
    void pollIntervalMustBeAtLeastOneMillisecond(long millis) {
        assertThatThrownBy(() -> new WorkerSettings(64, Duration.ofMillis(millis), WAIT))
                .isInstanceOf(InvalidWorkerSettingException.class)
                .hasMessage(
                        "POSTFLY_WORKER_POLL_INTERVAL_MS must be a whole number, 1 or more. It is "
                                + millis
                                + ".");
    }

    @Test
    void pollIntervalBelowOneMillisecondIsRefused() {
        assertThatThrownBy(() -> new WorkerSettings(64, Duration.ofNanos(999_999), WAIT))
                .isInstanceOf(InvalidWorkerSettingException.class);
    }

    @Test
    void timeToWaitAtShutdownCannotBeNegative() {
        assertThatThrownBy(() -> new WorkerSettings(64, INTERVAL, Duration.ofMillis(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void startupFailureNamesTheVariableAndSaysWhatToDo() {
        InvalidWorkerSettingException failure =
                catchSetting(() -> new WorkerSettings(0, INTERVAL, WAIT));

        FailureAnalysis analysis = new InvalidWorkerSettingFailureAnalyzer().analyze(failure);

        assertThat(analysis.getDescription())
                .isEqualTo(
                        "POSTFLY_WORKER_CONCURRENCY must be a whole number, 1 or more. It is 0.");
        assertThat(analysis.getAction())
                .startsWith("Set POSTFLY_WORKER_CONCURRENCY to 1 or more, or leave it out")
                .contains("POSTFLY_WORKER_ENABLED to false");
    }

    @Test
    void startupFailureNamesThePollIntervalWhenThatIsWrong() {
        InvalidWorkerSettingException failure =
                catchSetting(() -> new WorkerSettings(64, Duration.ZERO, WAIT));

        FailureAnalysis analysis = new InvalidWorkerSettingFailureAnalyzer().analyze(failure);

        assertThat(analysis.getAction()).startsWith("Set POSTFLY_WORKER_POLL_INTERVAL_MS to 1");
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidWorkerSettingFailureAnalyzer.class);
    }

    private static InvalidWorkerSettingException catchSetting(Runnable settings) {
        try {
            settings.run();
        } catch (InvalidWorkerSettingException e) {
            return e;
        }
        throw new AssertionError("The settings were accepted");
    }
}
