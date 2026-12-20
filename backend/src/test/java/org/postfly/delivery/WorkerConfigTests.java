package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/** The worker as the application starts it, here on a queue that is always empty. */
@ExtendWith(OutputCaptureExtension.class)
class WorkerConfigTests {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    // As Spring Boot sets an application up: it is what reads "30s" as a time.
                    .withInitializer(context ->
                            context.getBeanFactory()
                                    .setConversionService(
                                            ApplicationConversionService.getSharedInstance()))
                    .withUserConfiguration(WorkerConfig.class)
                    .withBean(DeliveryRepository.class, WorkerConfigTests::emptyQueue)
                    .withBean(
                            DeliveryMetrics.class,
                            () -> new DeliveryMetrics(new SimpleMeterRegistry(), emptyQueue()))
                    .withBean(
                            AttemptRunner.class,
                            () -> new AttemptRunner(null, null, null, null, null, () -> 0.5));

    @Test
    void workerRunsWithTheApplicationAndStopsWithIt(CapturedOutput output) {
        DeliveryWorker[] worker = new DeliveryWorker[1];

        runner.run(context -> {
            worker[0] = context.getBean(DeliveryWorker.class);

            assertThat(worker[0].isRunning()).isTrue();
            assertThat(worker[0].settings())
                    .isEqualTo(
                            new WorkerSettings(64, Duration.ofMillis(500), Duration.ofSeconds(30)));
            assertThat(output.getOut())
                    .contains(
                            "Sending deliveries: up to 64 at once, and the queue is checked every"
                                    + " 500 ms");
        });

        assertThat(worker[0].isRunning()).isFalse();
    }

    @Test
    void settingsReachTheWorker(CapturedOutput output) {
        runner.withPropertyValues(
                        "postfly.worker.concurrency=3",
                        "postfly.worker.poll-interval-ms=250",
                        "spring.lifecycle.timeout-per-shutdown-phase=7s")
                .run(context -> {
                    assertThat(context.getBean(DeliveryWorker.class).settings())
                            .as("the worker waits at shutdown for as long as Spring gives it")
                            .isEqualTo(
                                    new WorkerSettings(
                                            3, Duration.ofMillis(250), Duration.ofSeconds(7)));
                    assertThat(output.getOut())
                            .contains("up to 3 at once, and the queue is checked every 250 ms");
                });
    }

    @Test
    void instanceCanBeToldToSendNothing(CapturedOutput output) {
        runner.withPropertyValues("postfly.worker.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(DeliveryWorker.class);
                    assertThat(output.getOut())
                            .contains(
                                    "This instance sends no deliveries: POSTFLY_WORKER_ENABLED is"
                                            + " false")
                            .doesNotContain("Sending deliveries");
                });
    }

    @Test
    void enabledWorkerSaysNothingAboutSendingNoDeliveries(CapturedOutput output) {
        runner.withPropertyValues("postfly.worker.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(DeliveryWorker.class);
                    assertThat(output.getOut()).doesNotContain("sends no deliveries");
                });
    }

    @Test
    void startupFailsWhenTheWorkerMaySendNothingAtATime() {
        runner.withPropertyValues("postfly.worker.concurrency=0")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidWorkerSettingException.class)
                                .hasMessageStartingWith("POSTFLY_WORKER_CONCURRENCY must be"));
    }

    @Test
    void startupFailsWithAPollIntervalOfZero() {
        runner.withPropertyValues("postfly.worker.poll-interval-ms=0")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidWorkerSettingException.class)
                                .hasMessageStartingWith("POSTFLY_WORKER_POLL_INTERVAL_MS must be"));
    }

    /** A worker that is switched off is not held up by settings that it does not use. */
    @Test
    void settingsOfAWorkerThatIsOffAreNotChecked() {
        runner.withPropertyValues("postfly.worker.enabled=false", "postfly.worker.concurrency=0")
                .run(context -> assertThat(context).hasNotFailed());
    }

    /** The beans read the properties; {@code application.yml} fills them from the variables. */
    @Test
    void settingsComeFromTheEnvironmentVariablesThatTheDocumentationNames() throws IOException {
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty("POSTFLY_WORKER_ENABLED", "false")
                        .withProperty("POSTFLY_WORKER_CONCURRENCY", "7")
                        .withProperty("POSTFLY_WORKER_POLL_INTERVAL_MS", "125");
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);

        assertThat(environment.getProperty("postfly.worker.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("postfly.worker.concurrency")).isEqualTo("7");
        assertThat(environment.getProperty("postfly.worker.poll-interval-ms")).isEqualTo("125");
    }

    @Test
    void withoutTheVariablesTheDefaultsOfTheDocumentationApply() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);

        assertThat(environment.getProperty("postfly.worker.enabled")).isEqualTo("true");
        assertThat(environment.getProperty("postfly.worker.concurrency")).isEqualTo("64");
        assertThat(environment.getProperty("postfly.worker.poll-interval-ms")).isEqualTo("500");
    }

    /** A repository whose queue has nothing in it. Nothing else of it is used here. */
    private static DeliveryRepository emptyQueue() {
        return (DeliveryRepository)
                Proxy.newProxyInstance(
                        DeliveryRepository.class.getClassLoader(),
                        new Class<?>[] {DeliveryRepository.class},
                        (proxy, method, arguments) ->
                                switch (method.getName()) {
                                    case "claimDue" -> List.of();
                                    case "putBackAbandoned" -> 0;
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> proxy == arguments[0];
                                    case "toString" -> "a queue that is always empty";
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }
}
