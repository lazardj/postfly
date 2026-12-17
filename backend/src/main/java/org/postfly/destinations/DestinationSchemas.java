package org.postfly.destinations;

import static org.postfly.openapi.ApiSchema.mapOf;
import static org.postfly.openapi.ApiSchema.orNull;
import static org.postfly.openapi.ApiSchema.text;
import static org.postfly.openapi.ApiSchema.truth;
import static org.postfly.openapi.ApiSchema.wholeNumber;

import io.swagger.v3.oas.models.media.Schema;
import java.util.Map;
import org.postfly.openapi.ApiSchema;
import org.postfly.openapi.ApiSchemas;
import org.springframework.stereotype.Component;

/**
 * What the OpenAPI document says about the fields of a destination. {@link DestinationService}
 * reads them one by one, so no class stands for them.
 */
@Component
class DestinationSchemas implements ApiSchemas {

    /** What a request for a new destination can name. */
    static final String NEW = "NewDestination";

    /** What a change of a destination can name. */
    static final String CHANGE = "DestinationChange";

    @Override
    public Map<String, Schema<?>> schemas() {
        return Map.of(NEW, fields(true), CHANGE, fields(false));
    }

    /**
     * @param ofANewOne whether the fields are those of a new destination. A new destination needs a
     *     name and a URL, and takes {@code null} for any other field as if the field were left out.
     *     A change takes {@code null} only where a destination can be without the value.
     */
    private static Schema<?> fields(boolean ofANewOne) {
        ApiSchema.Fields fields = ApiSchema.fields();
        if (ofANewOne) {
            fields.required(DestinationService.NAME, text());
            fields.required(DestinationService.URL, text());
        } else {
            fields.optional(DestinationService.NAME, text());
            fields.optional(DestinationService.URL, text());
        }
        Schema<?> timeout =
                wholeNumber(DestinationService.TIMEOUT_MS_MIN, DestinationService.TIMEOUT_MS_MAX);
        Schema<?> concurrency = wholeNumber(1, DestinationService.MAX_CONCURRENCY_MAX);
        // A header is set by its value and removed by null, one by one. Null in place of all of
        // them removes them all.
        return fields.optional(DestinationService.HEADERS, orNull(mapOf(orNull(text()))))
                .optional(DestinationService.SIGNING_SECRET, orNull(text()))
                .optional(DestinationService.TIMEOUT_MS, ofANewOne ? orNull(timeout) : timeout)
                .optional(
                        DestinationService.MAX_CONCURRENCY,
                        ofANewOne ? orNull(concurrency) : concurrency)
                .optional(DestinationService.PAUSED, ofANewOne ? orNull(truth()) : truth())
                .schema();
    }
}
