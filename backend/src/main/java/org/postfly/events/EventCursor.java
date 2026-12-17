package org.postfly.events;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Where a list of events goes on: after the event that was the last one of the page before. The
 * events are listed by the time they were received, the newest first. Two events can have the same
 * time, and then the id decides.
 *
 * <p>A cursor names its event by both, and not by the id alone: the event may be deleted by the
 * time the next page is asked for, and the place where it was is still the place to go on from.
 *
 * @param receivedAt when the last event of the page before was received
 * @param id the id of that event
 */
public record EventCursor(Instant receivedAt, UUID id) {

    private static final Pattern ID =
            Pattern.compile(
                    "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                    Pattern.CASE_INSENSITIVE);

    /** The times that PostgreSQL can compare an event's time with. */
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59.999999999Z");

    private static final String SEPARATOR = ",";

    /** The cursor as an answer has it: text that means nothing to who gets it. */
    public String encode() {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((receivedAt + SEPARATOR + id).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @param text what a request sent as its cursor
     * @return the cursor, or empty if the text is not one that {@link #encode} gives
     */
    public static Optional<EventCursor> decode(String text) {
        if (text == null) {
            return Optional.empty();
        }
        try {
            String decoded =
                    new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
            int separator = decoded.indexOf(SEPARATOR);
            if (separator < 0) {
                return Optional.empty();
            }
            String id = decoded.substring(separator + 1);
            Instant receivedAt = Instant.parse(decoded.substring(0, separator));
            if (!ID.matcher(id).matches()
                    || receivedAt.isBefore(EARLIEST)
                    || receivedAt.isAfter(LATEST)) {
                return Optional.empty();
            }
            return Optional.of(new EventCursor(receivedAt, UUID.fromString(id)));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
