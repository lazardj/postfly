package org.postfly.delivery;

/** Why a delivery exists. */
public enum DeliveryOrigin {
    /** The event was received and routed to the connection. */
    INGEST("ingest"),
    /** A user replayed the event. */
    REPLAY("replay"),
    /** A user retried a failed delivery. */
    MANUAL_RETRY("manual_retry");

    private final String dbValue;

    DeliveryOrigin(String dbValue) {
        this.dbValue = dbValue;
    }

    /** The value stored in {@code deliveries.origin}. */
    public String dbValue() {
        return dbValue;
    }

    public static DeliveryOrigin fromDbValue(String dbValue) {
        for (DeliveryOrigin origin : values()) {
            if (origin.dbValue.equals(dbValue)) {
                return origin;
            }
        }
        throw new IllegalArgumentException("Unknown delivery origin: " + dbValue);
    }
}
