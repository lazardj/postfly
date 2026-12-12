package org.postfly.destinations;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.postfly.crypto.EncryptedValue;

/** A URL that Postfly delivers events to. */
@Entity
@Table(name = "destinations")
public class Destination {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    private String name;

    private String url;

    /** The encrypted JSON object of headers to add to every request, or {@code null}. */
    @Column(name = "headers_enc")
    private EncryptedValue headers;

    /** The encrypted secret that outbound requests are signed with, or {@code null} for none. */
    @Column(name = "signing_secret_enc")
    private EncryptedValue signingSecret;

    /** How long one delivery attempt may take. */
    private int timeoutMs = 10_000;

    /** How many deliveries may be in flight to this destination at once. */
    private int maxConcurrency = 5;

    /** Whether deliveries to this destination are held back. */
    private boolean paused;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected Destination() {}

    /**
     * A destination that is not paused, with no headers of its own and no signing secret. An
     * attempt may take 10 seconds, and 5 deliveries may be in flight at once.
     */
    public Destination(String name, String url) {
        this.name = name;
        this.url = url;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void rename(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public EncryptedValue getHeaders() {
        return headers;
    }

    public void setHeaders(EncryptedValue headers) {
        this.headers = headers;
    }

    public EncryptedValue getSigningSecret() {
        return signingSecret;
    }

    public void setSigningSecret(EncryptedValue signingSecret) {
        this.signingSecret = signingSecret;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getMaxConcurrency() {
        return maxConcurrency;
    }

    public void setMaxConcurrency(int maxConcurrency) {
        this.maxConcurrency = maxConcurrency;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
