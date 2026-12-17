package org.postfly.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UuidGenerator;

/** Someone who can sign in to Postfly. In this version every user is an admin. */
@Entity
@Table(name = "users")
public class User {

    /** The only role there is. */
    public static final String ADMIN = "admin";

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /** What the user signs in with, as {@link EmailAddress#normalize} returns it. */
    private String email;

    /** The password as {@link PasswordHasher} hashed it. The password itself is never stored. */
    private String passwordHash;

    private String role = ADMIN;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    protected User() {}

    /**
     * An admin.
     *
     * @param email the address in the form that {@link EmailAddress#normalize} returns
     * @param passwordHash the password, hashed by {@link PasswordHasher}
     */
    public User(String email, String passwordHash) {
        this.email = email;
        this.passwordHash = passwordHash;
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    /**
     * @param passwordHash the new password, hashed by {@link PasswordHasher}
     */
    public void changePassword(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getRole() {
        return role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
