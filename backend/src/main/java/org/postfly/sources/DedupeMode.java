package org.postfly.sources;

/** How a source recognizes a webhook it has already received. */
public enum DedupeMode {
    /** By the id the provider gives each webhook, for example GitHub's delivery id. */
    PROVIDER_ID("provider_id"),
    /** By a hash of the request body. */
    BODY_HASH("body_hash"),
    /** By the value of the header named in {@link Source#getDedupeHeader()}. */
    HEADER("header"),
    /** Every request is a new event. */
    NONE("none");

    private final String dbValue;

    DedupeMode(String dbValue) {
        this.dbValue = dbValue;
    }

    /** The value stored in {@code sources.dedupe_mode}. */
    public String dbValue() {
        return dbValue;
    }

    public static DedupeMode fromDbValue(String dbValue) {
        for (DedupeMode mode : values()) {
            if (mode.dbValue.equals(dbValue)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("Unknown dedupe mode: " + dbValue);
    }
}
