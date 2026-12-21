package org.postfly.stats;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.postfly.delivery.AttemptCount;
import org.postfly.delivery.DeliveryAttemptRepository;
import org.postfly.events.EventCount;
import org.postfly.events.EventRepository;
import org.postfly.stats.Activity.Attempts;
import org.postfly.stats.Activity.Part;
import org.postfly.stats.Activity.SourceEvents;
import org.springframework.stereotype.Service;

/**
 * Counts what came in and what was tried in a period, for the dashboard. Nothing is kept: every
 * call counts anew, so the numbers are right at every instance and after a restart.
 *
 * <p>A call asks the database two questions, one after the other and with no transaction around
 * them, so that it holds one database connection at a time. Each question reads the rows of the
 * period by their time, through an index, so a call costs by what arrived and was tried in the
 * period, and not by what the database holds.
 */
@Service
class ActivityService {

    /** Of two sources with as many webhooks, the one whose id is first as a text comes first. */
    private static final Comparator<SourceEvents> MOST_FIRST =
            Comparator.comparingLong(SourceEvents::count)
                    .reversed()
                    .thenComparing(events -> events.sourceId().toString());

    private final EventRepository events;
    private final DeliveryAttemptRepository attempts;
    private final Clock clock;

    ActivityService(EventRepository events, DeliveryAttemptRepository attempts, Clock clock) {
        this.events = events;
        this.attempts = attempts;
        this.clock = clock;
    }

    /**
     * @param period the period, back from now
     * @param zone the time zone whose hours and days the parts of the period begin at
     */
    Activity of(Period period, ZoneId zone) {
        List<Instant> bounds = period.bounds(clock.instant(), zone);
        Instant[] array = bounds.toArray(Instant[]::new);
        int count = bounds.size() - 1;

        List<List<SourceEvents>> received = new ArrayList<>();
        Attempts[] tried = new Attempts[count];
        for (int part = 0; part < count; part++) {
            received.add(new ArrayList<>());
            tried[part] = Attempts.NONE;
        }
        for (EventCount row :
                events.countBySourceInParts(array, bounds.getFirst(), bounds.getLast())) {
            received.get(row.getPart() - 1)
                    .add(new SourceEvents(row.getSourceId(), row.getCount()));
        }
        for (AttemptCount row :
                attempts.countByResultInParts(array, bounds.getFirst(), bounds.getLast())) {
            tried[row.getPart() - 1] =
                    new Attempts(row.getSucceeded(), row.getOtherStatus(), row.getNoAnswer());
        }

        List<Part> parts = new ArrayList<>();
        for (int part = 0; part < count; part++) {
            List<SourceEvents> bySource = received.get(part);
            bySource.sort(MOST_FIRST);
            parts.add(
                    new Part(
                            bounds.get(part),
                            bounds.get(part + 1),
                            List.copyOf(bySource),
                            tried[part]));
        }
        return new Activity(period.getName(), zone.getId(), parts);
    }
}
