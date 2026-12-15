package org.postfly.auth;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * A key that a program sends to use the API. This row holds the hash of the key and its first
 * characters (see {@link ApiKeySecret}). The key itself is shown once, when it is created.
 *
 * <p>Hibernate inserts a key and never updates it. The two things that change, the time of its last
 * use and whether it is revoked, are changed by statements in {@link ApiKeyRepository}. Writing the
 * whole row back could undo a revocation that happened in the meantime.
 */
@Entity
@Immutable
@Table(name = "api_keys")
public class ApiKey {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private String name;

    private String prefix;

    private String keyHash;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    private Instant createdAt;

    private Instant lastUsedAt;

    private Instant revokedAt;

    protected ApiKey() {}

    /**
     * @param name what the key is called, to tell it from the others
     * @param prefix the start of the key as {@link ApiKeySecret#prefixOf} returns it
     * @param keyHash the key as {@link ApiKeySecret#hash} returns it
     * @param createdBy the user who creates the key
     * @param now the time the key is created at
     */
    public ApiKey(String name, String prefix, String keyHash, User createdBy, Instant now) {
        this.name = name;
        this.prefix = prefix;
        this.keyHash = keyHash;
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    /** The first characters of the key. They are no secret. */
    public String getPrefix() {
        return prefix;
    }

    public String getKeyHash() {
        return keyHash;
    }

    /** Who created the key, or {@code null} if that user is gone. */
    public User getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /**
     * When the key was last used, give or take the time between two notes of that, or {@code null}
     * if it never was.
     */
    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    /** When the key was revoked, or {@code null} if it still lets its holder in. */
    public Instant getRevokedAt() {
        return revokedAt;
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }
}
