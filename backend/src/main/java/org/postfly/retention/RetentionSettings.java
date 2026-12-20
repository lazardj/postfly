package org.postfly.retention;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Objects;

/**
 * How long Postfly keeps events, and when it deletes those that are older.
 *
 * @param days how many days an event is kept after it arrived
 * @param time the time of day at which the older events are deleted, every day, in UTC
 */
public record RetentionSettings(int days, LocalTime time) {

    static final String DAYS = "POSTFLY_RETENTION_DAYS";
    static final String TIME = "POSTFLY_RETENTION_TIME";

    /** Hours and minutes: {@code 03:00}, and {@code 3:00} too. */
    private static final DateTimeFormatter HOURS_AND_MINUTES =
            DateTimeFormatter.ofPattern("H:mm").withResolverStyle(ResolverStyle.STRICT);

    /**
     * @throws InvalidRetentionSettingException if Postfly cannot keep events for this long
     */
    public RetentionSettings {
        if (days < 1) {
            throw new InvalidRetentionSettingException(
                    DAYS, DAYS + " must be a whole number, 1 or more. It is " + days + ".");
        }
        Objects.requireNonNull(time);
    }

    /**
     * The settings with the time as it is written in {@value #TIME}.
     *
     * @throws InvalidRetentionSettingException if a value cannot be used
     */
    static RetentionSettings of(int days, String time) {
        try {
            return new RetentionSettings(days, LocalTime.parse(time.strip(), HOURS_AND_MINUTES));
        } catch (DateTimeParseException e) {
            throw new InvalidRetentionSettingException(
                    TIME,
                    TIME + " must be a time of day in UTC, in hours and minutes, such as 03:00.");
        }
    }
}
