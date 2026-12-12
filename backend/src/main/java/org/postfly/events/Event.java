package org.postfly.events;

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
import org.hibernate.type.SqlTypes;
import org.postfly.common.Header;
import org.postfly.common.HeadersConverter;
import org.postfly.sources.Source;

/**
 * One request that a source received, exactly as it arrived. An event never changes.
 *
 * <p>Events are stored with {@link EventRepository#insertUnlessDuplicate(NewEvent)}, which leaves
 * out a repeated webhook. That is why this class has no public constructor and no setters: it only
 * reads what was stored. The id and the time of receipt are given by the database.
 *
 * <p>The source is loaded only when it is read, which needs a transaction. Its id can be read at
 * any time, without loading it.
 *
 * <p>{@link #toString()} shows neither the headers, the query string nor the body, so an event can
 * be logged safely.
 */
@Entity
@Immutable
@Table(name = "events")
public class Event {

    @Id private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_id")
    private Source source;

    /**
     * The key that identifies a repeated webhook, or {@code null} if the source does not
     * deduplicate.
     */
    private String dedupeKey;

    private String method;

    private String path;

    /** The raw query string without the question mark, or {@code null}. */
    private String query;

    /** Every request header, in the order and case it was sent. */
    @Convert(converter = HeadersConverter.class)
    @JdbcTypeCode(SqlTypes.JSON)
    private List<Header> headers;

    /** The exact bytes of the request body. */
    private byte[] body;

    private String contentType;

    /** Whether the source's verifier accepted the signature. */
    private boolean verified;

    private Instant receivedAt;

    protected Event() {}

    public UUID getId() {
        return id;
    }

    public Source getSource() {
        return source;
    }

    public String getDedupeKey() {
        return dedupeKey;
    }

    public String getMethod() {
        return method;
    }

    public String getPath() {
        return path;
    }

    public String getQuery() {
        return query;
    }

    /** The headers in the order they were sent. The list cannot be changed. */
    public List<Header> getHeaders() {
        return headers;
    }

    /**
     * The body as it was received. This is the stored array and not a copy, because a body can be
     * large: treat it as read-only.
     */
    public byte[] getBody() {
        return body;
    }

    public String getContentType() {
        return contentType;
    }

    public boolean isVerified() {
        return verified;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    @Override
    public String toString() {
        return "Event[id=%s, sourceId=%s, method=%s, path=%s, bodyBytes=%d]"
                .formatted(id, source.getId(), method, path, body.length);
    }
}
