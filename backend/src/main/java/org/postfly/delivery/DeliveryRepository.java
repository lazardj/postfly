package org.postfly.delivery;

import java.sql.ResultSet;
import java.sql.SQLException;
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
