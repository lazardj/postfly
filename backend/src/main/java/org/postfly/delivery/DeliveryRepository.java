package org.postfly.delivery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.postfly.common.Columns;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DeliveryRepository {

    private final JdbcClient jdbc;

    DeliveryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Stores a new delivery. A pending delivery is due at once, by the database's clock, which is
     * also the clock that later decides whether it is due. A filtered delivery is never due.
     */
    public Delivery insert(NewDelivery delivery) {
        return jdbc.sql(
                        """
                        INSERT INTO deliveries
                          (event_id, connection_id, destination_id, state, origin, replay_of,
                           next_attempt_at)
                        VALUES
                          (:eventId, :connectionId, :destinationId, :state, :origin, :replayOf,
                           CASE WHEN :dueNow THEN now() END)
                        RETURNING *
                        """)
                .param("eventId", delivery.eventId())
                .param("connectionId", delivery.connectionId())
                .param("destinationId", delivery.destinationId())
                .param("state", delivery.state().name())
                .param("origin", delivery.origin().dbValue())
                .param("replayOf", delivery.replayOf())
                .param("dueNow", delivery.state() == DeliveryState.PENDING)
                .query(DeliveryRepository::map)
                .single();
    }

    public Optional<Delivery> findById(UUID id) {
        return jdbc.sql("SELECT * FROM deliveries WHERE id = :id")
                .param("id", id)
                .query(DeliveryRepository::map)
                .optional();
    }

    /** The deliveries of one event, oldest first. */
    public List<Delivery> findByEventId(UUID eventId) {
        return jdbc.sql("SELECT * FROM deliveries WHERE event_id = :eventId ORDER BY id")
                .param("eventId", eventId)
                .query(DeliveryRepository::map)
                .list();
    }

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
     * {@link Delivery#lockedUntil()}, which is the time one attempt may take at the destination
     * plus {@code leaseMargin}. The caller has until then to store the result of the attempt. After
     * that the delivery counts as abandoned and is put back in the queue.
     *
     * @param leaseMargin the time a caller has on top of the destination's timeout
     * @return the claimed deliveries, the longest due first
     */
    public List<Delivery> claimDue(int limit, Duration leaseMargin) {
        if (limit <= 0) {
            return List.of();
        }
        // SKIP LOCKED passes over the rows that another claim is taking right now, instead of
        // waiting for them. A row that another claim took just before is seen in its new state,
        // IN_FLIGHT, and so is not due any more.
        return jdbc.sql(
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
                        """)
                .param("limit", limit)
                .param("marginMs", leaseMargin.toMillis())
                .query(DeliveryRepository::map)
                .list();
    }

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
    public boolean release(UUID id, int attemptNumber, Duration delay) {
        return jdbc.sql(
                                """
                                UPDATE deliveries
                                SET state = CASE WHEN attempt_count > 1 THEN 'RETRYING'
                                                 ELSE 'PENDING' END,
                                    attempt_count = attempt_count - 1,
                                    next_attempt_at = now() + :delayMs * interval '1 millisecond',
                                    locked_until = NULL,
                                    updated_at = now()
                                WHERE id = :id
                                  AND state = 'IN_FLIGHT'
                                  AND attempt_count = :attemptNumber
                                """)
                        .param("id", id)
                        .param("attemptNumber", attemptNumber)
                        .param("delayMs", delay.toMillis())
                        .update()
                > 0;
    }

    private static Delivery map(ResultSet rs, int rowNum) throws SQLException {
        return new Delivery(
                Columns.uuid(rs, "id"),
                Columns.uuid(rs, "event_id"),
                Columns.uuid(rs, "connection_id"),
                Columns.uuid(rs, "destination_id"),
                DeliveryState.valueOf(rs.getString("state")),
                DeliveryOrigin.fromDbValue(rs.getString("origin")),
                Columns.uuid(rs, "replay_of"),
                rs.getInt("attempt_count"),
                Columns.instant(rs, "next_attempt_at"),
                Columns.instant(rs, "locked_until"),
                Columns.integer(rs, "last_status"),
                rs.getString("last_error"),
                Columns.instant(rs, "created_at"),
                Columns.instant(rs, "updated_at"));
    }
}
