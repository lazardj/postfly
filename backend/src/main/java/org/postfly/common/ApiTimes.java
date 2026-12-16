package org.postfly.common;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * The moments that a request can name, in a query parameter or in a field: written as ISO 8601 has
 * them with their time zone, {@code 2026-01-31T12:00:00Z} or {@code 2026-01-31T13:00:00+01:00}.
 */
final class ApiTimes {

    /** What a value is refused with that is no such moment. It takes the name of the value. */
    static final String MESSAGE =
            "The value of %s must be a time with its time zone, such as 2026-01-31T12:00:00Z.";

    /** The times that a request can name. PostgreSQL has no room for much more. */
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59.999999999Z");

    private ApiTimes() {}

    /**
     * @return the moment, or empty if the text is not a time with its time zone, or one in a year
     *     that the database cannot store
     */
    static Optional<Instant> parse(String text) {
        try {
            Instant time = Instant.parse(text);
            if (!time.isBefore(EARLIEST) && !time.isAfter(LATEST)) {
                return Optional.of(time);
            }
        } catch (DateTimeParseException e) {
            // Empty below, as a time that there cannot be.
        }
        return Optional.empty();
    }
}
