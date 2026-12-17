package org.postfly.delivery;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.postfly.connections.RetryPolicy;

/**
 * Decides what an attempt means for its delivery: delivered, to be tried again, or failed.
 *
 * <ul>
 *   <li>An answer with a 2xx status: delivered.
 *   <li>An answer with 408, 429 or a 5xx status, a timeout, a connection that failed: tried again.
 *   <li>An answer with another 4xx status: failed, or tried again if the retry policy says so.
 *   <li>Anything else, such as a redirect or an address that Postfly does not send to: failed.
 *   <li>Whatever the reason, a delivery whose attempts are used up is not tried again.
 * </ul>
 */
public final class RetryRules {

    /**
     * A destination can ask for a longer wait with {@code Retry-After}, up to this many times the
     * wait of the retry policy. Without a limit, one answer could park a delivery for years.
     */
    static final int LONGEST_REQUESTED_WAIT = 4;

    private RetryRules() {}

    /**
     * @param attemptNumber the number of the attempt that gave the result: 1 for the first one
     * @param policy the retry policy of the delivery's connection
     * @param now the time of the decision, for a {@code Retry-After} that names a date
     * @param roll a random number from 0 to 1, 1 not included, that places the wait within the
     *     policy's jitter: 0 gives the shortest wait, 0.5 the wait as scheduled
     */
    public static DeliveryOutcome decide(
            AttemptResult result, int attemptNumber, RetryPolicy policy, Instant now, double roll) {
        if (!(roll >= 0 && roll < 1)) {
            throw new IllegalArgumentException("The roll must be from 0 to 1, 1 not included");
        }
        if (result instanceof AttemptResult.Response response && is2xx(response.status())) {
            return new DeliveryOutcome.Succeeded();
        }
        if (!canBeRetried(result, policy) || attemptNumber >= policy.maxAttempts()) {
            return new DeliveryOutcome.Failed();
        }
        Duration scheduled = policy.waitAfter(attemptNumber);
        Duration wait = withJitter(scheduled, policy.jitter(), roll);
        Optional<Duration> requested = requestedWait(result, now);
        if (requested.isPresent()) {
            // The destination can make the wait longer, never shorter: an answer that says
            // "at once" every time would use up all attempts within seconds.
            Duration allowed =
                    shorter(requested.get(), scheduled.multipliedBy(LONGEST_REQUESTED_WAIT));
            wait = longer(wait, allowed);
        }
        return new DeliveryOutcome.Retry(wait);
    }

    private static boolean canBeRetried(AttemptResult result, RetryPolicy policy) {
        return switch (result) {
            case AttemptResult.Failure failure -> failure.retryable();
            case AttemptResult.Response response -> {
                int status = response.status();
                yield status == 408
                        || status == 429
                        || (status >= 500 && status <= 599)
                        || (policy.retryOn4xx() && status >= 400 && status <= 499);
            }
        };
    }

    /** Whether the status says that the destination took the request. */
    static boolean is2xx(int status) {
        return status >= 200 && status <= 299;
    }

    /** The wait, moved by up to the jitter's part of it in either direction. */
    private static Duration withJitter(Duration wait, double jitter, double roll) {
        double factor = 1 + jitter * (2 * roll - 1);
        return Duration.ofMillis(Math.round(wait.toMillis() * factor));
    }

    private static Optional<Duration> requestedWait(AttemptResult result, Instant now) {
        if (!(result instanceof AttemptResult.Response response)) {
            return Optional.empty();
        }
        return response.headers().stream()
                .filter(header -> header.name().equalsIgnoreCase("Retry-After"))
                .findFirst()
                .flatMap(header -> RetryAfter.parse(header.value(), now));
    }

    private static Duration shorter(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static Duration longer(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
