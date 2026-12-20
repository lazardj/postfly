package org.postfly.logging;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Puts the id that the URL of a request of the API names into the {@link LogContext}: that of a
 * source ({@code /api/sources/{id}} and below), an event, a delivery or a destination. The lines of
 * the request then have it, those of what the request starts too, such as a test request to a
 * destination.
 *
 * <p>An id that is no UUID is not put: it is a text of the request, and the handler refuses it.
 */
final class LogContextInterceptor implements HandlerInterceptor {

    private static final Map<String, Consumer<UUID>> BY_PATTERN =
            Map.of(
                    "/api/sources/{id}", LogContext::source,
                    "/api/events/{id}", LogContext::event,
                    "/api/deliveries/{id}", LogContext::delivery,
                    "/api/destinations/{id}", LogContext::destination);

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern == null
                || !(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)
                        instanceof Map<?, ?> variables)
                || !(variables.get("id") instanceof String id)) {
            return true;
        }
        String matched = pattern.toString();
        BY_PATTERN.forEach((start, put) -> {
            if (matched.equals(start) || matched.startsWith(start + "/")) {
                UUID parsed = parsed(id);
                if (parsed != null) {
                    put.accept(parsed);
                }
            }
        });
        return true;
    }

    private static UUID parsed(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
