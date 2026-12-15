package org.postfly.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.postfly.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stops someone who tries one password after another. Sign-ins that fail are counted over the last
 * {@link #WINDOW}, in two ways, and a sign-in over either limit is refused without a look at its
 * password:
 *
 * <ul>
 *   <li>{@link #PER_ADDRESS} from one address, whatever email address they name.
 *   <li>{@link #PER_EMAIL} for one email address, wherever they come from. That is what limits
 *       someone who has many addresses to send from.
 * </ul>
 *
 * <p>The count is in the database and not in memory, like everything about a sign-in: it holds at
 * every instance and after a restart.
 *
 * <p>An attempt is written down before its password is checked and taken back when the sign-in
 * succeeds. Counting first and writing down afterwards would let any number of requests through
 * that arrive at the same moment: each would find the count below the limit.
 *
 * <p>For the same reason nothing here takes part in a transaction of its caller. An attempt that
 * waits for such a transaction to end is one that no other request can count. Each statement has a
 * transaction of its own instead, see {@link SignInAttemptRepository}, so that a sign-in uses one
 * database connection at a time.
 */
@Service
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class SignInAttempts {

    /** The time that failed sign-ins are counted over. */
    public static final Duration WINDOW = Duration.ofMinutes(15);

    /** How many sign-ins from one address may fail in that time. */
    public static final int PER_ADDRESS = 10;

    /**
     * How many sign-ins for one email address may fail in that time. More than {@link
     * #PER_ADDRESS}, so that nobody can keep the admin out from one address alone. For the same
     * reason one address never counts for more than {@link #PER_ADDRESS} of them, also not while it
     * has more written down that are about to be refused.
     */
    public static final int PER_EMAIL = 20;

    /** Too many sign-ins have failed, so this one is not looked at. The details say how long. */
    static final String TOO_MANY = "too_many_sign_in_attempts";

    /** The name in the details of the number of seconds to wait. */
    static final String RETRY_AFTER_SECONDS = "retryAfterSeconds";

    private static final Logger log = LoggerFactory.getLogger(SignInAttempts.class);

    private final SignInAttemptRepository attempts;
    private final Clock clock;

    SignInAttempts(SignInAttemptRepository attempts, Clock clock) {
        this.attempts = attempts;
        this.clock = clock;
    }

    /**
     * A sign-in that may go on to have its password checked.
     *
     * @param address the sender, as it is counted
     * @param lastFromAddress whether the address has no further attempt if this one fails
     * @param lastForEmail the same, for the email address
     */
    record Attempt(UUID id, String address, boolean lastFromAddress, boolean lastForEmail) {}

    /**
     * Writes a sign-in down and says whether it may go on. Whoever calls this tells afterwards how
     * the sign-in ended, with {@link #succeeded} or {@link #failed}.
     *
     * @param remoteAddress the address that the request comes from
     * @param email the email address that was entered, as {@link EmailAddress#normalize} gives it
     * @throws ApiException with the status {@code 429} if too many sign-ins have failed
     */
    Attempt begin(String remoteAddress, String email) {
        Instant now = clock.instant();
        Instant since = now.minus(WINDOW);
        String address = ClientAddress.of(remoteAddress);
        String emailHash = hash(email);
        attempts.deleteMadeUntil(since);
        UUID id = attempts.saveAndFlush(new SignInAttempt(address, emailHash, now)).getId();
        long fromAddress = attempts.countByAddressAndAttemptedAtAfter(address, since);
        long forEmail = attempts.countForEmail(emailHash, since, PER_ADDRESS);
        if (fromAddress > PER_ADDRESS || forEmail > PER_EMAIL) {
            // An attempt that is refused does not count. Otherwise asking again would keep the
            // sender out for good.
            attempts.forget(id);
            Instant free = now;
            if (fromAddress > PER_ADDRESS) {
                free = later(free, attempts.earliestFromAddress(address, since).orElse(since));
            }
            if (forEmail > PER_EMAIL) {
                free = later(free, attempts.earliestForEmail(emailHash, since).orElse(since));
            }
            throw tooMany(Duration.between(now, free));
        }
        return new Attempt(id, address, fromAddress == PER_ADDRESS, forEmail == PER_EMAIL);
    }

    /** The sign-in was right, so it does not count. */
    void succeeded(Attempt attempt) {
        attempts.forget(attempt.id());
    }

    /**
     * The sign-in was wrong, so it stays written down. The log says when that was the last one that
     * a sender had, once and not for every request that is refused after it.
     */
    void failed(Attempt attempt) {
        if (attempt.lastFromAddress()) {
            log.warn(
                    "{} sign-ins from {} have failed within {} minutes. Sign-ins from there are"
                            + " refused until the earliest of them is that old.",
                    PER_ADDRESS,
                    attempt.address(),
                    WINDOW.toMinutes());
        }
        if (attempt.lastForEmail()) {
            log.warn(
                    "{} sign-ins for one email address have failed within {} minutes. Sign-ins"
                            + " for it are refused until the earliest of them is that old.",
                    PER_EMAIL,
                    WINDOW.toMinutes());
        }
    }

    /** What the database stores for the email address of an attempt: its SHA-256 hash, in hex. */
    static String hash(String email) {
        return SessionToken.hash(email);
    }

    /**
     * The later of now and the time at which the earliest attempt that counts is no longer counted.
     */
    private static Instant later(Instant free, Instant earliestAttempt) {
        Instant freeOfThis = earliestAttempt.plus(WINDOW);
        return freeOfThis.isAfter(free) ? freeOfThis : free;
    }

    private static ApiException tooMany(Duration wait) {
        // In whole seconds, rounded up, and never "now": the header takes whole seconds.
        long seconds = Math.max(1, wait.plusMillis(999).toSeconds());
        long minutes = (seconds + 59) / 60;
        String message =
                "Too many sign-ins have failed. Try again in %d %s."
                        .formatted(minutes, minutes == 1 ? "minute" : "minutes");
        return new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                TOO_MANY,
                message,
                Map.of(RETRY_AFTER_SECONDS, seconds),
                Map.of(HttpHeaders.RETRY_AFTER, String.valueOf(seconds)));
    }
}
