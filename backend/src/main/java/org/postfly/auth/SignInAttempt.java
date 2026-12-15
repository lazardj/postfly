package org.postfly.auth;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;

/**
 * A sign-in that failed, or one whose password is being checked right now. {@link SignInAttempts}
 * counts these rows.
 *
 * <p>Hibernate inserts and deletes an attempt and never updates it.
 */
@Entity
@Immutable
@Table(name = "sign_in_attempts")
public class SignInAttempt {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private String address;

    private String emailHash;

    private Instant attemptedAt;

    protected SignInAttempt() {}

    /**
     * @param address where the request came from, as {@link ClientAddress#of} names it
     * @param emailHash the email address that was tried, as {@link SignInAttempts#hash} returns it
     */
    public SignInAttempt(String address, String emailHash, Instant attemptedAt) {
        this.address = address;
        this.emailHash = emailHash;
        this.attemptedAt = attemptedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getAddress() {
        return address;
    }

    public String getEmailHash() {
        return emailHash;
    }

    public Instant getAttemptedAt() {
        return attemptedAt;
    }
}
