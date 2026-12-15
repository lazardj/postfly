package org.postfly.auth;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * A sign-in in a browser. The browser holds a token in a cookie, and this row holds the hash of it
 * (see {@link SessionToken}).
 *
 * <p>Hibernate inserts and deletes a session and never updates it. The one thing that changes, the
 * time of its last use, is moved forward by a statement in {@link SessionRepository}.
 */
@Entity
@Immutable
@Table(name = "sessions")
public class Session {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private User user;

    private String tokenHash;

    private Instant createdAt;

    private Instant lastSeenAt;

    private Instant expiresAt;

    protected Session() {}

    /**
     * @param tokenHash the token of the session as {@link SessionToken#hash} returns it
     * @param now the time the session starts at
     * @param expiresAt the time it ends at, even when it is in use
     */
    public Session(User user, String tokenHash, Instant now, Instant expiresAt) {
        this.user = user;
        this.tokenHash = tokenHash;
        this.createdAt = now;
        this.lastSeenAt = now;
        this.expiresAt = expiresAt;
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** When the session was last used, give or take the time between two notes of that. */
    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    /**
     * Whether the session still signs its user in: it has not reached its end, and it was used
     * within the time that a session may go unused.
     */
    public boolean isValidAt(Instant now, Duration mayGoUnused) {
        return now.isBefore(expiresAt) && now.isBefore(lastSeenAt.plus(mayGoUnused));
    }
}
