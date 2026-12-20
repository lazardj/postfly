package org.postfly.stats;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * A period that the activity is counted for, back from now, in parts. A part begins at a whole hour
 * of the clock of a time zone: every hour, at 0, 6, 12 and 18 o'clock, or at midnight. The last
 * part has the moment of the request in it, and ends after it.
 *
 * <p>The parts are hours and days of that clock, not lengths of time. When the clock is put
 * forward, a part with the hour that it skips is an hour shorter, and a part that would be that
 * hour alone is left out. When it is put back, a part with the hour that it has twice is an hour
 * longer.
 */
enum Period {
    /** The last 24 hours, an hour a part. */
    DAY("24h", 24, 1),
    /** The last 7 days, 6 hours a part. */
    WEEK("7d", 28, 6),
    /** The last 30 days, a day a part. */
    MONTH("30d", 30, 24);

    /** How a request names the period. */
    private final String name;

    private final int parts;
    private final int hoursAPart;

    Period(String name, int parts, int hoursAPart) {
        this.name = name;
        this.parts = parts;
        this.hoursAPart = hoursAPart;
    }

    /** The names of the periods, in their order. */
    static List<String> names() {
        return Arrays.stream(values()).map(Period::getName).toList();
    }

    /** The period with this name, or empty if there is none. */
    static Optional<Period> named(String name) {
        return Arrays.stream(values()).filter(period -> period.name.equals(name)).findFirst();
    }

    String getName() {
        return name;
    }

    /**
     * Where the parts begin, the earliest first, and where the last one ends: one moment more than
     * there are parts.
     *
     * @param now the moment that the last part has in it
     * @param zone the time zone whose clock the parts begin at
     */
    List<Instant> bounds(Instant now, ZoneId zone) {
        LocalDateTime local = LocalDateTime.ofInstant(now, zone);
        LocalDateTime current =
                local.truncatedTo(ChronoUnit.HOURS)
                        .withHour(local.getHour() / hoursAPart * hoursAPart);
        List<Instant> bounds = new ArrayList<>();
        for (int back = parts - 1; back >= -1; back--) {
            // A time that the clock skips is the moment at which the clock goes on, and one that
            // it has twice is the first of them.
            Instant bound = current.minusHours((long) back * hoursAPart).atZone(zone).toInstant();
            // A part of the clock that the time zone skips has no length, and is no part.
            if (bounds.isEmpty() || bound.isAfter(bounds.getLast())) {
                bounds.add(bound);
            }
        }
        return bounds;
    }
}
