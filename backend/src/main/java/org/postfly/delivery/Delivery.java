package org.postfly.delivery;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.postfly.connections.Connection;
import org.postfly.destinations.Destination;
import org.postfly.events.Event;

/**
 * One event going to one destination through one connection.
 *
 * <p>This class only reads deliveries, which is what {@code @Immutable} says. A delivery does
 * change, but only through the statements in {@link DeliveryRepository}. Each of them is one SQL
 * statement that checks what it changes and uses the database's clock, so that several workers and
 * several instances of Postfly can share the queue. That is why there is no public constructor and
 * no setter here.
 *
 * <p>The event, the connection, the destination and the delivery that is repeated are loaded only
 * when they are read, which needs a transaction. Their ids can be read at any time, without loading
 * them.
 */
@Entity
@Immutable
@Table(name = "deliveries")
public class Delivery {

    @Id private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "event_id")
    private Event event;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "connection_id")
    private Connection connection;

    /**
     * The connection's destination, copied here so the delivery worker does not have to look it up.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_id")
    private Destination destination;

    @Enumerated(EnumType.STRING)
    private DeliveryState state;

    private DeliveryOrigin origin;

    /**
     * The delivery this one repeats, for a replay or a manual retry, otherwise {@code null}. It is
     * also {@code null} once the repeated delivery has been deleted.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "replay_of")
    private Delivery replayOf;

    /** How many attempts have been started. */
    private int attemptCount;

    /** When the delivery is due, while it is waiting, otherwise {@code null}. */
    private Instant nextAttemptAt;

    /** Until when a worker holds the delivery, while it is in flight, otherwise {@code null}. */
    private Instant lockedUntil;

    /** The HTTP status of the latest attempt, or {@code null} if it got no response. */
    private Integer lastStatus;

    /** What went wrong in the latest attempt, or {@code null}. */
    private String lastError;

    private Instant createdAt;

    private Instant updatedAt;

    protected Delivery() {}

    public UUID getId() {
        return id;
    }

    public Event getEvent() {
        return event;
    }

    public Connection getConnection() {
        return connection;
    }

    public Destination getDestination() {
        return destination;
    }

    public DeliveryState getState() {
        return state;
    }

    public DeliveryOrigin getOrigin() {
        return origin;
    }

    public Delivery getReplayOf() {
        return replayOf;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public Integer getLastStatus() {
        return lastStatus;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
