package org.postfly.logging;

import java.util.List;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * The ids that a line of the log is about: of a source, an event, a delivery and a destination. The
 * JSON log ({@code POSTFLY_LOG_FORMAT=json}) has them as fields of their own, so that the lines of
 * one delivery, or of one destination, can be found by them. The text log does not show them: its
 * messages name the ids that matter.
 *
 * <p>They are kept for the thread (the MDC of SLF4J), from where they are known to the end of what
 * they are about: the end of a request ({@link LogContextFilter}), or the end of an attempt of a
 * delivery, which has a thread of its own. They are ids and nothing else: no slug, no URL and
 * nothing that a request brought.
 */
public final class LogContext {

    public static final String SOURCE_ID = "sourceId";
    public static final String EVENT_ID = "eventId";
    public static final String DELIVERY_ID = "deliveryId";
    public static final String DESTINATION_ID = "destinationId";

    /** Every field of the log context. */
    public static final List<String> FIELDS =
            List.of(SOURCE_ID, EVENT_ID, DELIVERY_ID, DESTINATION_ID);

    private LogContext() {}

    public static void source(UUID id) {
        MDC.put(SOURCE_ID, id.toString());
    }

    public static void event(UUID id) {
        MDC.put(EVENT_ID, id.toString());
    }

    public static void delivery(UUID id) {
        MDC.put(DELIVERY_ID, id.toString());
    }

    public static void destination(UUID id) {
        MDC.put(DESTINATION_ID, id.toString());
    }

    /** Takes every id away from the thread. */
    static void clear() {
        FIELDS.forEach(MDC::remove);
    }
}
