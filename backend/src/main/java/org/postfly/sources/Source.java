package org.postfly.sources;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import org.postfly.common.JsonNodeConverter;
import org.postfly.crypto.EncryptedValue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** An inbound endpoint. Webhooks sent to {@code /in/{slug}} belong to this source. */
@Entity
@Table(name = "sources")
public class Source {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /** The last part of the inbound URL. See {@link SourceSlug} for its rules. */
    private String slug;

    private String name;

    /** The name of the signature verifier: {@code none}, {@code hmac}, {@code github}, ... */
    private String verifier;

    /** The verifier's non-secret options, as a JSON object. */
    @Convert(converter = JsonNodeConverter.class)
    @JdbcTypeCode(SqlTypes.JSON)
    private JsonNode verifierConfig = JsonNodeFactory.instance.objectNode();

    /** The encrypted signing secret, or {@code null} if the source has none. */
    @Column(name = "secret_enc")
    private EncryptedValue secret;

    private DedupeMode dedupeMode = DedupeMode.PROVIDER_ID;

    /** The header to read when the mode is {@link DedupeMode#HEADER}, otherwise {@code null}. */
    private String dedupeHeader;

    private boolean enabled = true;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected Source() {}

    /**
     * An enabled source without a secret and without verifier options, which recognizes repeated
     * webhooks by the id that the provider gives them.
     */
    public Source(String slug, String name, String verifier) {
        this.slug = slug;
        this.name = name;
        this.verifier = verifier;
    }

    public UUID getId() {
        return id;
    }

    public String getSlug() {
        return slug;
    }

    public void setSlug(String slug) {
        this.slug = slug;
    }

    public String getName() {
        return name;
    }

    public void rename(String name) {
        this.name = name;
    }

    public String getVerifier() {
        return verifier;
    }

    public void setVerifier(String verifier) {
        this.verifier = verifier;
    }

    public JsonNode getVerifierConfig() {
        return verifierConfig;
    }

    public void setVerifierConfig(JsonNode verifierConfig) {
        this.verifierConfig = verifierConfig;
    }

    public EncryptedValue getSecret() {
        return secret;
    }

    public void setSecret(EncryptedValue secret) {
        this.secret = secret;
    }

    public DedupeMode getDedupeMode() {
        return dedupeMode;
    }

    public void setDedupeMode(DedupeMode dedupeMode) {
        this.dedupeMode = dedupeMode;
    }

    public String getDedupeHeader() {
        return dedupeHeader;
    }

    public void setDedupeHeader(String dedupeHeader) {
        this.dedupeHeader = dedupeHeader;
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
