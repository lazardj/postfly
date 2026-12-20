package org.postfly.delivery;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Starts the delivery worker with the application, unless the settings say not to. */
@Configuration(proxyBeanMethods = false)
class WorkerConfig {

    private static final Logger log = LoggerFactory.getLogger(WorkerConfig.class);

    WorkerConfig(@Value("${postfly.worker.enabled:true}") boolean enabled) {
        if (!enabled) {
            log.info(
                    "This instance sends no deliveries: POSTFLY_WORKER_ENABLED is false. Events"
                            + " that it receives wait for an instance that does.");
        }
    }

    /**
     * Spring starts the worker when the application is up, and stops it first when the application
     * shuts down. The worker then waits for the attempts that are under way, for as long as Spring
     * gives every part of the application to shut down.
     */
    @Bean
    @ConditionalOnProperty(name = "postfly.worker.enabled", matchIfMissing = true)
    DeliveryWorker deliveryWorker(
            DeliveryRepository deliveries,
            DeliveryMetrics metrics,
            AttemptRunner runner,
            @Value("${postfly.worker.concurrency:64}") int concurrency,
            @Value("${postfly.worker.poll-interval-ms:500}") long pollIntervalMs,
            @Value("${spring.lifecycle.timeout-per-shutdown-phase:30s}") Duration shutdownWait) {
        WorkerSettings settings =
                new WorkerSettings(concurrency, Duration.ofMillis(pollIntervalMs), shutdownWait);
        return new DeliveryWorker(deliveries, metrics, runner::run, settings);
    }
}
