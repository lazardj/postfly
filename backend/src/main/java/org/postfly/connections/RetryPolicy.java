package org.postfly.connections;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.postfly.common.InvalidInputException;
import org.postfly.common.JsonFields;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * How the failed deliveries of a connection are tried again.
 *
 * <p>The JSON form, here with the values that apply when a field is left out:
 *
 * <pre>{@code
 * {"maxAttempts": 8, "schedule": ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
 *  "jitter": 0.2, "retryOn4xx": false}
 * }</pre>
 *
 * @param maxAttempts how often a delivery is tried at most, the first try included
 * @param schedule the wait before the second try, before the third, and so on. When there are more
 *     tries than waits, the last wait is used again.
 * @param jitter how far a wait may be off, as a part of the wait. With 0.2, a wait of 10 seconds
 *     becomes anything from 8 to 12 seconds, so that retries do not all come at the same moment.
 * @param retryOn4xx whether a response with a 4xx status is tried again
 */
public record RetryPolicy(
        int maxAttempts, List<Duration> schedule, double jitter, boolean retryOn4xx) {

    public static final int MAX_ATTEMPTS_LIMIT = 100;

    /** A schedule has no use for more waits than there can be attempts. */
    public static final int MAX_WAITS = MAX_ATTEMPTS_LIMIT;

    public static final Duration SHORTEST_WAIT = Duration.ofSeconds(1);
    public static final Duration LONGEST_WAIT = Duration.ofDays(30);

    /** The policy of a connection that does not set its own. */
    public static final RetryPolicy DEFAULT =
            new RetryPolicy(
                    8,
                    List.of(
                            Duration.ofSeconds(10),
                            Duration.ofSeconds(30),
                            Duration.ofMinutes(2),
                            Duration.ofMinutes(10),
                            Duration.ofHours(1),
                            Duration.ofHours(6),
                            Duration.ofHours(12)),
                    0.2,
                    false);

    static final String MAX_ATTEMPTS = "maxAttempts";
    static final String SCHEDULE = "schedule";
    static final String JITTER = "jitter";
    static final String RETRY_ON_4XX = "retryOn4xx";

    static final Set<String> FIELDS = Set.of(MAX_ATTEMPTS, SCHEDULE, JITTER, RETRY_ON_4XX);

    private static final String FIELD = "retryPolicy";
    private static final Pattern WAIT = Pattern.compile("(\\d{1,9})([smhd])");

    public RetryPolicy {
        schedule = List.copyOf(schedule);
    }

    /**
     * Reads a policy from its JSON form and checks it. A field that is left out, or is null, gets
     * its value from {@link #DEFAULT}.
     *
     * @param json a JSON object. {@code null} and JSON null give the default policy.
     * @throws InvalidInputException if the policy cannot be used
     */
    public static RetryPolicy parse(JsonNode json) {
        if (json == null || json.isNull()) {
            return DEFAULT;
        }
        if (!json.isObject()) {
            throw invalid("The retry policy must be a JSON object");
        }
        for (String field : json.propertyNames()) {
            if (!FIELDS.contains(field)) {
                String shown = JsonFields.plainName(field);
                throw invalid(
                        (shown == null ? "Unknown field" : "Unknown field \"" + shown + "\"")
                                + ". A retry policy has \"maxAttempts\", \"schedule\","
                                + " \"jitter\" and \"retryOn4xx\"");
            }
        }
        return new RetryPolicy(
                maxAttempts(json.get(MAX_ATTEMPTS)),
                schedule(json.get(SCHEDULE)),
                jitter(json.get(JITTER)),
                retryOn4xx(json.get(RETRY_ON_4XX)));
    }

    /**
     * The wait of the schedule after a failed try, before jitter.
     *
     * @param attemptNumber the number of the try that failed: 1 for the first one
     */
    public Duration waitAfter(int attemptNumber) {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("Attempts are numbered from 1");
        }
        return schedule.get(Math.min(attemptNumber, schedule.size()) - 1);
    }

    /** The JSON form, with every field written out. */
    public JsonNode toJson() {
        ObjectNode json = JsonMapper.shared().createObjectNode();
        json.put(MAX_ATTEMPTS, maxAttempts);
        ArrayNode waits = json.putArray(SCHEDULE);
        for (Duration wait : schedule) {
            waits.add(format(wait));
        }
        json.put(JITTER, jitter);
        json.put(RETRY_ON_4XX, retryOn4xx);
        return json;
    }

    private static int maxAttempts(JsonNode node) {
        if (isNotSet(node)) {
            return DEFAULT.maxAttempts;
        }
        // Not for text, and not for a number with a part after the point: 3.0 is three, 3.5 is not.
        if (!node.canConvertToInt() || node.asInt() < 1 || node.asInt() > MAX_ATTEMPTS_LIMIT) {
            throw invalid("\"maxAttempts\" must be a whole number from 1 to " + MAX_ATTEMPTS_LIMIT);
        }
        return node.asInt();
    }

    private static List<Duration> schedule(JsonNode node) {
        if (isNotSet(node)) {
            return DEFAULT.schedule;
        }
        if (!node.isArray() || node.isEmpty()) {
            throw invalid(
                    "\"schedule\" must be a list with at least one wait, such as"
                            + " [\"10s\", \"2m\", \"1h\"]");
        }
        if (node.size() > MAX_WAITS) {
            throw invalid("\"schedule\" can have up to " + MAX_WAITS + " waits");
        }
        List<Duration> waits = new ArrayList<>();
        for (JsonNode entry : node) {
            waits.add(wait(entry));
        }
        return waits;
    }

    private static Duration wait(JsonNode node) {
        Matcher matcher = node.isString() ? WAIT.matcher(node.stringValue()) : null;
        if (matcher == null || !matcher.matches()) {
            throw invalid(
                    "Every wait in \"schedule\" must be a whole number and a unit, in quotes:"
                            + " s, m, h or d, for example \"30s\"");
        }
        long amount = Long.parseLong(matcher.group(1));
        Duration wait =
                switch (matcher.group(2)) {
                    case "s" -> Duration.ofSeconds(amount);
                    case "m" -> Duration.ofMinutes(amount);
                    case "h" -> Duration.ofHours(amount);
                    default -> Duration.ofDays(amount);
                };
        if (wait.compareTo(SHORTEST_WAIT) < 0 || wait.compareTo(LONGEST_WAIT) > 0) {
            throw invalid("Every wait in \"schedule\" must be from 1 second to 30 days");
        }
        return wait;
    }

    private static double jitter(JsonNode node) {
        if (isNotSet(node)) {
            return DEFAULT.jitter;
        }
        if (!node.isNumber() || !(node.doubleValue() >= 0 && node.doubleValue() <= 1)) {
            throw invalid("\"jitter\" must be a number from 0 to 1");
        }
        return node.doubleValue();
    }

    private static boolean retryOn4xx(JsonNode node) {
        if (isNotSet(node)) {
            return DEFAULT.retryOn4xx;
        }
        if (!node.isBoolean()) {
            throw invalid("\"retryOn4xx\" must be true or false");
        }
        return node.booleanValue();
    }

    private static boolean isNotSet(JsonNode node) {
        return node == null || node.isNull();
    }

    /** The wait in the largest unit that gives a whole number: 120 seconds is "2m". */
    private static String format(Duration wait) {
        long seconds = wait.toSeconds();
        if (seconds % 86_400 == 0) {
            return seconds / 86_400 + "d";
        }
        if (seconds % 3_600 == 0) {
            return seconds / 3_600 + "h";
        }
        if (seconds % 60 == 0) {
            return seconds / 60 + "m";
        }
        return seconds + "s";
    }

    /**
     * @param message what is wrong, without the full stop at its end
     */
    private static InvalidInputException invalid(String message) {
        return new InvalidInputException(FIELD, message + ".");
    }
}
