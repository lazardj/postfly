package org.postfly.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import org.postfly.common.Header;
import org.postfly.common.HeadersConverter;

/**
 * One HTTP try of a delivery. An attempt is stored once and never changes, which is what
 * {@code @Immutable} says.
 *
 * <p>The delivery is loaded only when it is read, which needs a transaction. Its id can be read at
 * any time, without loading it.
 */
@Entity
@Immutable
@Table(name = "delivery_attempts")
public class DeliveryAttempt {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "delivery_id")
    private Delivery delivery;

    /** 1 for the first try of the delivery, 2 for the second, and so on. */
    private int attemptNumber;

    /**
     * Set by the database when the attempt is stored, by its clock like every other time of a
     * delivery. An attempt that was just created does not have it yet: it is there once the attempt
     * is read from the database.
     */
    @Column(insertable = false, updatable = false)
    private Instant attemptedAt;

    /** The HTTP status of the response, or {@code null} if there was none. */
    private Integer statusCode;

    /** How long the try took, or {@code null} if no request was sent. */
    private Integer durationMs;

    /** The response headers, or {@code null} if there was no response. */
    @Convert(converter = HeadersConverter.class)
    @JdbcTypeCode(SqlTypes.JSON)
    private List<Header> responseHeaders;

    /** The start of the response body, or {@code null}. */
    private String responseSnippet;

    /**
     * What went wrong when it was not a plain HTTP status: a timeout, a refused connection, a
     * blocked address. Otherwise {@code null}.
     */
    private String error;

    protected DeliveryAttempt() {}

    public DeliveryAttempt(
            Delivery delivery,
            int attemptNumber,
            Integer statusCode,
            Integer durationMs,
            List<Header> responseHeaders,
            String responseSnippet,
            String error) {
        this.delivery = delivery;
        this.attemptNumber = attemptNumber;
        this.statusCode = statusCode;
        this.durationMs = durationMs;
        this.responseHeaders = responseHeaders;
        this.responseSnippet = responseSnippet;
        this.error = error;
    }

    public UUID getId() {
        return id;
    }

    public Delivery getDelivery() {
        return delivery;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    /** When the attempt was stored, or {@code null} for an attempt that was not read back yet. */
    public Instant getAttemptedAt() {
        return attemptedAt;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public Integer getDurationMs() {
        return durationMs;
    }

    public List<Header> getResponseHeaders() {
        return responseHeaders;
    }

    public String getResponseSnippet() {
        return responseSnippet;
    }

    public String getError() {
        return error;
    }
}
