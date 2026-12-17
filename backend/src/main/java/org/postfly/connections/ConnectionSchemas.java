package org.postfly.connections;

import static org.postfly.openapi.ApiSchema.id;
import static org.postfly.openapi.ApiSchema.listOf;
import static org.postfly.openapi.ApiSchema.named;
import static org.postfly.openapi.ApiSchema.number;
import static org.postfly.openapi.ApiSchema.orNull;
import static org.postfly.openapi.ApiSchema.text;
import static org.postfly.openapi.ApiSchema.truth;
import static org.postfly.openapi.ApiSchema.wholeNumber;

import io.swagger.v3.oas.models.media.Schema;
import java.util.Map;
import org.postfly.connections.filter.FilterRules;
import org.postfly.openapi.ApiSchema;
import org.postfly.openapi.ApiSchemas;
import org.springframework.stereotype.Component;

/**
 * What the OpenAPI document says about the fields of a connection, and about its two settings that
 * are stored as JSON: the filter rules and the retry policy. {@link ConnectionService} reads them
 * one by one, so no class stands for them.
 */
@Component
class ConnectionSchemas implements ApiSchemas {

    /** What a request for a new connection can name. */
    static final String NEW = "NewConnection";

    /** What a change of a connection can name. */
    static final String CHANGE = "ConnectionChange";

    static final String FILTER_RULE = "FilterRule";

    /** The rules of a connection: a list, which is empty for a connection that has none. */
    static final String FILTER_RULES = "FilterRules";

    /** The retry policy as an answer has it: with every field written out. */
    static final String RETRY_POLICY = "RetryPolicy";

    /** The retry policy as a request gives it: a field that is left out gets its default. */
    static final String NEW_RETRY_POLICY = "NewRetryPolicy";

    @Override
    public Map<String, Schema<?>> schemas() {
        return Map.of(
                NEW,
                fields(true),
                CHANGE,
                fields(false),
                FILTER_RULE,
                FilterRules.ruleSchema(),
                FILTER_RULES,
                listOf(named(FILTER_RULE)),
                RETRY_POLICY,
                retryPolicy(false),
                NEW_RETRY_POLICY,
                retryPolicy(true));
    }

    /**
     * @param ofANewOne whether the fields are those of a new connection. A new connection needs a
     *     source and a destination, and takes {@code null} for any other field as if the field were
     *     left out. A change cannot name another source or destination.
     */
    private static Schema<?> fields(boolean ofANewOne) {
        ApiSchema.Fields fields = ApiSchema.fields();
        if (ofANewOne) {
            fields.required(ConnectionService.SOURCE_ID, id());
            fields.required(ConnectionService.DESTINATION_ID, id());
        }
        // A connection can be without a name. Without rules it takes every event, and without a
        // policy of its own it has the one that every connection starts with.
        return fields.optional(ConnectionService.NAME, orNull(text()))
                .optional(ConnectionService.FILTER_RULES, orNull(named(FILTER_RULES)))
                .optional(ConnectionService.RETRY_POLICY, orNull(named(NEW_RETRY_POLICY)))
                .optional(ConnectionService.ENABLED, ofANewOne ? orNull(truth()) : truth())
                .schema();
    }

    private static Schema<?> retryPolicy(boolean ofARequest) {
        Schema<?> maxAttempts = wholeNumber(1, RetryPolicy.MAX_ATTEMPTS_LIMIT);
        // A wait is a whole number and a unit: "30s", "2m", "1h", "7d".
        Schema<?> schedule = listOf(text());
        Schema<?> jitter = number(0, 1);
        Schema<?> retryOn4xx = truth();
        ApiSchema.Fields fields = ApiSchema.fields();
        if (ofARequest) {
            return fields.optional(RetryPolicy.MAX_ATTEMPTS, orNull(maxAttempts))
                    .optional(RetryPolicy.SCHEDULE, orNull(schedule))
                    .optional(RetryPolicy.JITTER, orNull(jitter))
                    .optional(RetryPolicy.RETRY_ON_4XX, orNull(retryOn4xx))
                    .schema();
        }
        return fields.required(RetryPolicy.MAX_ATTEMPTS, maxAttempts)
                .required(RetryPolicy.SCHEDULE, schedule)
                .required(RetryPolicy.JITTER, jitter)
                .required(RetryPolicy.RETRY_ON_4XX, retryOn4xx)
                .schema();
    }
}
