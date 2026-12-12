package org.postfly.connections;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import org.postfly.common.JsonNodeConverter;
import org.postfly.destinations.Destination;
import org.postfly.sources.Source;
import tools.jackson.databind.JsonNode;

/**
 * Sends the events of one source to one destination. A source with several connections fans out to
 * several destinations.
 *
 * <p>A connection keeps its source and its destination for life. Both are loaded only when they are
 * read, which needs a transaction. Their ids can be read at any time, without loading them.
 */
@Entity
@Table(name = "connections")
public class Connection {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "source_id", updatable = false)
    private Source source;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_id", updatable = false)
    private Destination destination;

    /** An optional label, or {@code null}. */
    private String name;

    /**
     * The rules an event must match to be delivered, as a JSON array, or {@code null} to deliver
     * every event. See {@link org.postfly.connections.filter.FilterRules}.
     */
    @Convert(converter = JsonNodeConverter.class)
    @JdbcTypeCode(SqlTypes.JSON)
    private JsonNode filterRules;

    /** How failed deliveries are retried, as a JSON object. See {@link RetryPolicy}. */
    @Convert(converter = JsonNodeConverter.class)
    @JdbcTypeCode(SqlTypes.JSON)
    private JsonNode retryPolicy;

    private boolean enabled = true;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected Connection() {}

    /**
     * An enabled connection without a name, which delivers every event and retries with the default
     * policy.
     */
    public Connection(Source source, Destination destination) {
        this.source = source;
        this.destination = destination;
        // Set here and not at the field, so that it is not built for every connection that is read.
        this.retryPolicy = RetryPolicy.DEFAULT.toJson();
    }

    public UUID getId() {
        return id;
    }

    public Source getSource() {
        return source;
    }

    public Destination getDestination() {
        return destination;
    }

    public String getName() {
        return name;
    }

    public void rename(String name) {
        this.name = name;
    }

    public JsonNode getFilterRules() {
        return filterRules;
    }

    public void setFilterRules(JsonNode filterRules) {
        this.filterRules = filterRules;
    }

    public JsonNode getRetryPolicy() {
        return retryPolicy;
    }

    public void setRetryPolicy(JsonNode retryPolicy) {
        this.retryPolicy = retryPolicy;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
