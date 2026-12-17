package org.postfly.stats;

import jakarta.servlet.http.HttpServletRequest;
import org.postfly.common.QueryParams;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The numbers for the dashboard: what the queue holds, and how many deliveries failed and were not
 * sent again, for each destination. A signed-in user and an API key can both read them.
 */
@RestController
@RequestMapping("/api/stats")
class StatsController {

    private final StatsService stats;

    StatsController(StatsService stats) {
        this.stats = stats;
    }

    @GetMapping
    Stats getStats(HttpServletRequest request) {
        QueryParams.takesNone(request);
        return stats.now();
    }
}
