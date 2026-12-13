package org.postfly.delivery;

import java.time.Duration;

/**
 * How the delivery worker of this instance runs.
 *
 * @param concurrency how many deliveries the instance sends at once, at most
 * @param pollInterval how long the worker waits before it looks at the queue again, when nothing
 *     tells it sooner that there is room for more
 * @param shutdownWait how long a stopping worker waits for the deliveries that are being sent
 */
public record WorkerSettings(int concurrency, Duration pollInterval, Duration shutdownWait) {

    static final String CONCURRENCY = "POSTFLY_WORKER_CONCURRENCY";
    static final String POLL_INTERVAL = "POSTFLY_WORKER_POLL_INTERVAL_MS";

    /**
     * @throws InvalidWorkerSettingException if the worker cannot run with a value
     */
    public WorkerSettings {
        if (concurrency < 1) {
            throw new InvalidWorkerSettingException(CONCURRENCY, concurrency);
        }
        if (pollInterval.toMillis() < 1) {
            throw new InvalidWorkerSettingException(POLL_INTERVAL, pollInterval.toMillis());
        }
        if (shutdownWait.isNegative()) {
            throw new IllegalArgumentException("The time to wait at shutdown cannot be negative");
        }
    }
}
