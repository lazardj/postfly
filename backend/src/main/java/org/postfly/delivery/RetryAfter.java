package org.postfly.delivery;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads the {@code Retry-After} header, with which a destination says how long to wait before the
 * next request. The value is a number of seconds or a date (RFC 9110, section 10.2.3).
 */
final class RetryAfter {

    /** A number with more digits is a wait of centuries, whatever its exact value. */
    private static final int DIGITS_THAT_COUNT = 9;

    private static final Pattern SECONDS = Pattern.compile("\\d+");

    // The names are written out, so that they do not depend on the language data of the JVM.
    private static final Map<Long, String> MONTHS =
            numbered(
                    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov",
                    "Dec");
    private static final Map<Long, String> DAYS =
            numbered("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun");
    private static final Map<Long, String> LONG_DAYS =
            numbered("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday");

    /** {@code Sun Nov 6 08:49:37 1994}, as the C function asctime writes a date. */
    private static final DateTimeFormatter ASCTIME =
            new DateTimeFormatterBuilder()
                    .parseCaseInsensitive()
                    .appendText(ChronoField.DAY_OF_WEEK, DAYS)
                    .appendLiteral(' ')
                    .appendText(ChronoField.MONTH_OF_YEAR, MONTHS)
                    .appendLiteral(' ')
                    .padNext(2)
                    .appendValue(ChronoField.DAY_OF_MONTH)
                    .appendPattern(" HH:mm:ss yyyy")
                    .toFormatter(Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private RetryAfter() {}

    /**
     * The wait that the header asks for, counted from {@code now}.
     *
     * @param value the value of the header
     * @return the wait, which is zero for a date that has passed, or empty if the value is neither
     *     a number of seconds nor a date
     */
    static Optional<Duration> parse(String value, Instant now) {
        String text = value.strip();
        if (SECONDS.matcher(text).matches()) {
            return Optional.of(seconds(text));
        }
        return date(text, now)
                .map(date -> Duration.between(now, date))
                .map(wait -> wait.isNegative() ? Duration.ZERO : wait);
    }

    private static Duration seconds(String digits) {
        String significant = digits.replaceFirst("^0+(?=\\d)", "");
        if (significant.length() > DIGITS_THAT_COUNT) {
            significant = "9".repeat(DIGITS_THAT_COUNT);
        }
        return Duration.ofSeconds(Long.parseLong(significant));
    }

    /**
     * A date in one of the three forms that HTTP allows (RFC 9110, section 5.6.7). Senders write
     * the first one. The other two are old, and every reader of HTTP dates has to accept them.
     */
    private static Optional<Instant> date(String text, Instant now) {
        List<DateTimeFormatter> forms =
                List.of(DateTimeFormatter.RFC_1123_DATE_TIME, rfc850(now), ASCTIME);
        for (DateTimeFormatter form : forms) {
            try {
                return Optional.of(Instant.from(form.parse(text)));
            } catch (DateTimeException e) {
                // Not in this form. Try the next one.
            }
        }
        return Optional.empty();
    }

    /**
     * {@code Sunday, 06-Nov-94 08:49:37 GMT}. The year has two digits. It is read as the year that
     * is at most 50 years ahead of now, as RFC 9110 says.
     */
    private static DateTimeFormatter rfc850(Instant now) {
        int earliestYear = now.atOffset(ZoneOffset.UTC).getYear() - 49;
        return new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendText(ChronoField.DAY_OF_WEEK, LONG_DAYS)
                .appendPattern(", dd-")
                .appendText(ChronoField.MONTH_OF_YEAR, MONTHS)
                .appendLiteral('-')
                .appendValueReduced(ChronoField.YEAR, 2, 2, earliestYear)
                .appendPattern(" HH:mm:ss 'GMT'")
                .toFormatter(Locale.ROOT)
                .withZone(ZoneOffset.UTC);
    }

    /** The names by their number, from 1. */
    private static Map<Long, String> numbered(String... names) {
        Map<Long, String> byNumber = new HashMap<>();
        for (int i = 0; i < names.length; i++) {
            byNumber.put(i + 1L, names[i]);
        }
        return Map.copyOf(byNumber);
    }
}
