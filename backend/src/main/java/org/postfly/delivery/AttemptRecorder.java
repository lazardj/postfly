package org.postfly.delivery;

import java.util.ArrayList;
import java.util.List;
import org.postfly.common.Header;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores what an attempt came to: the attempt itself, for the history of the delivery, and the new
 * state of the delivery. Both are stored in one transaction, or neither.
 */
@Service
public class AttemptRecorder {

    /** What {@link #record} did. */
    public enum Recording {
        /** The attempt is stored and the delivery is in its new state. */
        STORED,
        /**
         * The claim had run out before the result came, and the delivery went back in the queue.
         * The attempt is stored, because it was made. The delivery is left as it is.
         */
        CLAIM_LOST,
        /** The delivery was deleted in the meantime. Nothing is stored. */
        DELIVERY_GONE
    }

    /** The answer's body is kept up to this length: 2 KB of plain text. */
    static final int SNIPPET_CHARS = 2048;

    /** The answer's headers are kept up to this length, names and values counted together. */
    static final int HEADER_CHARS = 8192;

    static final int ERROR_CHARS = 1000;

    /** U+FFFD, the character that stands for one that could not be kept. */
    static final char REPLACEMENT = (char) 0xFFFD;

    private final DeliveryRepository deliveries;
    private final DeliveryAttemptRepository attempts;
    private final TransactionTemplate transaction;

    AttemptRecorder(
            DeliveryRepository deliveries,
            DeliveryAttemptRepository attempts,
            TransactionTemplate transaction) {
        this.deliveries = deliveries;
        this.attempts = attempts;
        this.transaction = transaction;
    }

    /**
     * @param claimed the delivery as the claim returned it
     * @param result what the attempt came to
     * @param outcome what that means for the delivery, as {@link RetryRules} decided
     */
    public Recording record(Delivery claimed, AttemptResult result, DeliveryOutcome outcome) {
        Integer status =
                result instanceof AttemptResult.Response response ? response.status() : null;
        String error =
                result instanceof AttemptResult.Failure failure
                        ? storable(failure.error(), ERROR_CHARS)
                        : null;
        return transaction.execute(tx -> {
            // The delivery first: changing it also keeps it from being deleted before
            // the attempt is stored.
            boolean changed = finish(claimed, outcome, status, error);
            if (!changed && !deliveries.lockIfPresent(claimed.getId())) {
                return Recording.DELIVERY_GONE;
            }
            // The attempt points at the delivery by a reference, which is only its id. Given
            // the claimed delivery itself, which this transaction has not read, Hibernate would
            // read it from the database first to see whether it exists.
            Delivery delivery = deliveries.getReferenceById(claimed.getId());
            int attemptNumber = claimed.getAttemptCount();
            // Written at once, so that a failure shows here and not when the transaction ends.
            attempts.saveAndFlush(attempt(delivery, attemptNumber, result, status, error));
            return changed ? Recording.STORED : Recording.CLAIM_LOST;
        });
    }

    private boolean finish(
            Delivery claimed, DeliveryOutcome outcome, Integer status, String error) {
        return switch (outcome) {
            case DeliveryOutcome.Succeeded succeeded -> {
                if (status == null) {
                    throw new IllegalArgumentException("A delivery succeeds with an answer only");
                }
                yield deliveries.succeed(claimed.getId(), claimed.getAttemptCount(), status);
            }
            case DeliveryOutcome.Retry retry ->
                    deliveries.retryLater(
                            claimed.getId(),
                            claimed.getAttemptCount(),
                            status,
                            error,
                            retry.delay());
            case DeliveryOutcome.Failed failed ->
                    deliveries.fail(claimed.getId(), claimed.getAttemptCount(), status, error);
        };
    }

    private static DeliveryAttempt attempt(
            Delivery delivery,
            int attemptNumber,
            AttemptResult result,
            Integer status,
            String error) {
        return switch (result) {
            case AttemptResult.Response response ->
                    new DeliveryAttempt(
                            delivery,
                            attemptNumber,
                            status,
                            response.durationMs(),
                            storable(response.headers()),
                            storable(response.bodySnippet(), SNIPPET_CHARS),
                            null);
            case AttemptResult.Failure failure ->
                    new DeliveryAttempt(
                            delivery, attemptNumber, null, failure.durationMs(), null, null, error);
        };
    }

    /** The headers from the first one on, for as long as they fit in {@link #HEADER_CHARS}. */
    private static List<Header> storable(List<Header> headers) {
        List<Header> kept = new ArrayList<>();
        int room = HEADER_CHARS;
        for (Header header : headers) {
            room -= header.name().length() + header.value().length();
            if (room < 0) {
                break;
            }
            kept.add(new Header(storable(header.name()), storable(header.value())));
        }
        return kept;
    }

    private static String storable(String text, int maxChars) {
        if (text == null) {
            return null;
        }
        int end = Math.min(text.length(), maxChars);
        if (end < text.length() && end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            // Do not keep half of a character that takes two chars.
            end--;
        }
        return storable(text.substring(0, end));
    }

    /**
     * The text without the one character that PostgreSQL cannot store in text or JSON: the zero
     * character. An answer is someone else's data and can contain anything.
     */
    private static String storable(String text) {
        return text.indexOf('\u0000') < 0 ? text : text.replace('\u0000', REPLACEMENT);
    }
}
