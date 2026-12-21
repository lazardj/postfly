package org.postfly.stats;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Set;
import org.postfly.common.InvalidInputException;
import org.postfly.common.QueryParams;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The numbers for the dashboard: what the queue holds, how many deliveries failed and were not sent
 * again for each destination, and what came in and was tried in a period. A signed-in user and an
 * API key can both read them.
 */
@RestController
@RequestMapping("/api/stats")
class StatsController {

    /** The query parameters of the activity. */
    static final String PERIOD = "period";

    static final String TIME_ZONE = "timeZone";

    /** The period and the time zone of a request that names none. */
    static final String DEFAULT_PERIOD = "24h";

    static final String DEFAULT_TIME_ZONE = "UTC";

    private final StatsService stats;
    private final ActivityService activity;

    StatsController(StatsService stats, ActivityService activity) {
        this.stats = stats;
        this.activity = activity;
    }

    @GetMapping
    Stats getStats() {
        return stats.now();
    }

    /**
     * What came in and what was tried in the period, part by part. It takes these parameters:
     *
     * <ul>
     *   <li>{@code period}: {@code 24h} by hour, {@code 7d} by 6 hours, {@code 30d} by day
     *   <li>{@code timeZone}: the time zone whose hours and days the parts begin at, such as {@code
     *       Europe/Berlin}
     * </ul>
     */
    @GetMapping("/activity")
    @Parameter(
            name = PERIOD,
            in = ParameterIn.QUERY,
            schema =
                    @Schema(
                            type = "string",
                            allowableValues = {"24h", "7d", "30d"},
                            defaultValue = DEFAULT_PERIOD))
    @Parameter(
            name = TIME_ZONE,
            in = ParameterIn.QUERY,
            schema = @Schema(type = "string", defaultValue = DEFAULT_TIME_ZONE))
    Activity getActivity(HttpServletRequest request) {
        QueryParams params = QueryParams.of(request, Set.of(PERIOD, TIME_ZONE));
        return activity.of(period(params), zone(params));
    }

    private static Period period(QueryParams params) {
        String name = params.has(PERIOD) ? params.raw(PERIOD) : DEFAULT_PERIOD;
        return Period.named(name)
                .orElseThrow(() ->
                        new InvalidInputException(
                                PERIOD,
                                "The value of %s must be one of %s."
                                        .formatted(PERIOD, String.join(", ", Period.names()))));
    }

    private static ZoneId zone(QueryParams params) {
        String name = params.has(TIME_ZONE) ? params.raw(TIME_ZONE) : DEFAULT_TIME_ZONE;
        try {
            return ZoneId.of(name);
        } catch (DateTimeException e) {
            throw new InvalidInputException(
                    TIME_ZONE,
                    "The value of %s must be a time zone, such as Europe/Berlin or UTC."
                            .formatted(TIME_ZONE));
        }
    }
}
