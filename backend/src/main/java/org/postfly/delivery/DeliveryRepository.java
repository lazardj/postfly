package org.postfly.delivery;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads deliveries and holds the statements of the delivery queue.
 *
 * <p>The queue statements are SQL. Each is a single statement that checks what it changes and takes
 * its times from the database's clock, which is what lets several workers and several instances of
 * Postfly share the queue. Where such a statement needs a value in another form than the caller has
 * it, a method with a body takes the caller's form and calls the statement.
 *
 * <p>The statements change rows behind Hibernate's back. Those that only change, and return nothing
 * to read, make Hibernate forget what it has read, so that a delivery read afterwards is read anew.
 */
public interface DeliveryRepository extends JpaRepository<Delivery, UUID> {

    /** The deliveries of one event, oldest first. */
    List<Delivery> findByEventIdOrderById(UUID eventId);

    /**
     * Stores a new delivery. A pending delivery is due at once, by the database's clock, which is
     * also the clock that later decides whether it is due. A filtered delivery is never due.
     *
     * @return the id of the new delivery
     */
    default UUID insert(NewDelivery delivery) {
        return insert(
                delivery.eventId(),
                delivery.connectionId(),
                delivery.destinationId(),
                delivery.state().name(),
                delivery.origin().dbValue(),
                delivery.replayOf(),
                delivery.state() == DeliveryState.PENDING);
    }

    /** The statement behind {@link #insert(NewDelivery)}, which is the one to call. */
    @Query(
            value =
                    """
                    INSERT INTO deliveries
                      (event_id, connection_id, destination_id, state, origin, replay_of,
                       next_attempt_at)
                    VALUES
                      (:eventId, :connectionId, :destinationId, :state, :origin, :replayOf,
                       CASE WHEN :dueNow THEN now() END)
                    RETURNING id
                    """,
            nativeQuery = true)
    UUID insert(
            UUID eventId,
            UUID connectionId,
            UUID destinationId,
            String state,
            String origin,
            UUID replayOf,
            boolean dueNow);

    /**
     * Takes deliveries that are due off the queue for sending: the longest due first, at most
     * {@code limit} of them. Each one becomes {@code IN_FLIGHT} and its attempt count goes up by
     * one, so the count is the number of the attempt that the caller is about to make.
     *
     * <p>A delivery is due when it is pending or waiting for a retry and its time has come, by the
     * database's clock. Deliveries to a paused destination stay where they are.
     *
     * <p>No delivery is handed out twice: callers that claim at the same moment, in this instance
     * or in another one, get different deliveries. A claim does not last for ever. It ends at
     * {@link Delivery#getLockedUntil()}, which is the time one attempt may take at the destination
     * plus {@code leaseMargin}. The caller has until then to store the result of the attempt. After
     * that the delivery counts as abandoned and is put back in the queue.
     *
     * <p>Call this outside a transaction, as the worker does. Inside one, a delivery that the
     * transaction has read before comes back as it was read then, not as the claim left it.
     *
     * @param leaseMargin the time a caller has on top of the destination's timeout
     * @return the claimed deliveries, the longest due first
     */
    default List<Delivery> claimDue(int limit, Duration leaseMargin) {
        return limit <= 0 ? List.of() : claimDue(limit, leaseMargin.toMillis());
    }

    /**
     * The statement behind {@link #claimDue(int, Duration)}, which is the one to call.
     *
     * <p>SKIP LOCKED passes over the rows that another claim is taking right now, instead of
     * waiting for them. A row that another claim took just before is seen in its new state,
     * IN_FLIGHT, and so is not due any more.
     *
     * <p>A caller without a transaction gets one for this statement, so that the claim is committed
     * whatever the connection pool does with statements outside a transaction.
     */
    @Transactional
    @Query(
            value =
                    """
                    WITH due AS (
                      SELECT d.id, d.next_attempt_at AS due_at, dst.timeout_ms
                      FROM deliveries d
                      JOIN destinations dst ON dst.id = d.destination_id AND NOT dst.paused
                      WHERE d.state IN ('PENDING', 'RETRYING') AND d.next_attempt_at <= now()
                      ORDER BY d.next_attempt_at
                      LIMIT :limit
                      FOR UPDATE OF d SKIP LOCKED
                    ),
                    claimed AS (
                      UPDATE deliveries d
                      SET state = 'IN_FLIGHT',
                          attempt_count = d.attempt_count + 1,
                          next_attempt_at = NULL,
                          locked_until =
                            now() + (due.timeout_ms + :marginMs) * interval '1 millisecond',
                          updated_at = now()
                      FROM due
                      WHERE d.id = due.id
                      RETURNING d.*, due.due_at
                    )
                    SELECT * FROM claimed ORDER BY due_at, id
                    """,
            nativeQuery = true)
    List<Delivery> claimDue(int limit, long marginMs);

    /**
     * Puts a claimed delivery back in the queue without an attempt having been made, for example
     * because its destination already has as many requests in flight as it allows. The claim does
     * not count as an attempt: the attempt count goes back by one.
     *
     * @param attemptNumber the delivery's attempt count as the claim returned it. It makes sure
     *     that this is still the caller's claim.
     * @param delay how long the delivery waits before it is due again
     * @return whether the delivery was put back. {@code false} means the claim was no longer the
     *     caller's: it ran out, or the delivery is gone. Nothing is changed then.
     */
    default boolean release(UUID id, int attemptNumber, Duration delay) {
        return release(id, attemptNumber, delay.toMillis()) > 0;
    }

    /** The statement behind {@link #release(UUID, int, Duration)}, which is the one to call. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE deliveries
                    SET state = CASE WHEN attempt_count > 1 THEN 'RETRYING' ELSE 'PENDING' END,
                        attempt_count = attempt_count - 1,
                        next_attempt_at = now() + :delayMs * interval '1 millisecond',
                        locked_until = NULL,
                        updated_at = now()
                    WHERE id = :id
                      AND state = 'IN_FLIGHT'
                      AND attempt_count = :attemptNumber
                    """,
            nativeQuery = true)
    int release(UUID id, int attemptNumber, long delayMs);

    /**
     * Ends a claimed attempt with the delivery delivered.
     *
     * <p>This and the two methods after it change the delivery only while the claim is still the
     * caller's: the delivery is in flight, and its attempt count is the one the claim returned.
     * They return whether they changed it. {@code false} means that the claim ran out and the
     * delivery went back in the queue, or that the delivery is gone.
     *
     * @param attemptNumber the delivery's attempt count as the claim returned it
     * @param status the HTTP status of the destination's answer
     */
    default boolean succeed(UUID id, int attemptNumber, int status) {
        return finish(id, attemptNumber, DeliveryState.SUCCEEDED.name(), status, null, false, 0)
                > 0;
    }

    /**
     * Ends a claimed attempt that failed, and makes the delivery due again after the delay. See
     * {@link #succeed} for the return value.
     *
     * @param status the HTTP status of the destination's answer, or {@code null} if there was none
     * @param error what went wrong if there was no answer, otherwise {@code null}
     */
    default boolean retryLater(
            UUID id, int attemptNumber, Integer status, String error, Duration delay) {
        return finish(
                        id,
                        attemptNumber,
                        DeliveryState.RETRYING.name(),
                        status,
                        error,
                        true,
                        delay.toMillis())
                > 0;
    }

    /**
     * Ends a claimed attempt that failed, with the delivery failed for good. See {@link #succeed}
     * for the return value.
     *
     * @param status the HTTP status of the destination's answer, or {@code null} if there was none
     * @param error what went wrong if there was no answer, otherwise {@code null}
     */
    default boolean fail(UUID id, int attemptNumber, Integer status, String error) {
        return finish(id, attemptNumber, DeliveryState.FAILED.name(), status, error, false, 0) > 0;
    }

    /**
     * The statement behind {@link #succeed}, {@link #retryLater} and {@link #fail}, which are the
     * ones to call.
     *
     * @param retry whether the delivery is due again, after {@code delayMs}
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE deliveries
                    SET state = :state,
                        next_attempt_at =
                          CASE WHEN :retry THEN now() + :delayMs * interval '1 millisecond' END,
                        locked_until = NULL,
                        last_status = :status,
                        last_error = :error,
                        updated_at = now()
                    WHERE id = :id
                      AND state = 'IN_FLIGHT'
                      AND attempt_count = :attemptNumber
                    """,
            nativeQuery = true)
    int finish(
            UUID id,
            int attemptNumber,
            String state,
            Integer status,
            String error,
            boolean retry,
            long delayMs);

    /**
     * Whether the delivery exists. If it does, it cannot be deleted until the calling transaction
     * ends, so that rows which belong to it can be stored in that transaction.
     */
    default boolean lockIfPresent(UUID id) {
        return lock(id).isPresent();
    }

    /** The statement behind {@link #lockIfPresent}, which is the one to call. */
    @Query(value = "SELECT id FROM deliveries WHERE id = :id FOR KEY SHARE", nativeQuery = true)
    Optional<UUID> lock(UUID id);
}
