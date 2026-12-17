package org.postfly.sources;

import static org.postfly.openapi.ApiSchema.anyObject;
import static org.postfly.openapi.ApiSchema.named;
import static org.postfly.openapi.ApiSchema.oneOf;
import static org.postfly.openapi.ApiSchema.orNull;
import static org.postfly.openapi.ApiSchema.text;
import static org.postfly.openapi.ApiSchema.truth;

import io.swagger.v3.oas.models.media.Schema;
import java.util.Arrays;
import java.util.Map;
import org.postfly.openapi.ApiSchema;
import org.postfly.openapi.ApiSchemas;
import org.springframework.stereotype.Component;

/**
 * What the OpenAPI document says about the fields of a source. {@link SourceService} reads them one
 * by one, so no class stands for them.
 */
@Component
class SourceSchemas implements ApiSchemas {

    /** What a request for a new source can name. */
    static final String NEW = "NewSource";

    /** What a change of a source can name. */
    static final String CHANGE = "SourceChange";

    /** The options of a verifier. Which ones there are depends on the verifier. */
    static final String VERIFIER_CONFIG = "VerifierConfig";

    static final String DEDUPE_MODE = "DedupeMode";

    @Override
    public Map<String, Schema<?>> schemas() {
        return Map.of(
                NEW,
                fields(true),
                CHANGE,
                fields(false),
                VERIFIER_CONFIG,
                anyObject(),
                DEDUPE_MODE,
                oneOf(Arrays.stream(DedupeMode.values()).map(DedupeMode::dbValue).toList()));
    }

    /**
     * @param ofANewOne whether the fields are those of a new source. A new source needs a name and
     *     a verifier, and takes {@code null} for any other field as if the field were left out. A
     *     change takes {@code null} only where a source can be without the value.
     */
    private static Schema<?> fields(boolean ofANewOne) {
        ApiSchema.Fields fields = ApiSchema.fields();
        if (ofANewOne) {
            fields.required(SourceService.NAME, text());
            fields.required(SourceService.VERIFIER, text());
        } else {
            fields.optional(SourceService.NAME, text());
            fields.optional(SourceService.VERIFIER, text());
        }
        return fields.optional(SourceService.SLUG, ofANewOne ? orNull(text()) : text())
                .optional(SourceService.VERIFIER_CONFIG, orNull(named(VERIFIER_CONFIG)))
                .optional(SourceService.SECRET, orNull(text()))
                .optional(
                        SourceService.DEDUPE_MODE,
                        ofANewOne ? orNull(named(DEDUPE_MODE)) : named(DEDUPE_MODE))
                .optional(SourceService.DEDUPE_HEADER, orNull(text()))
                .optional(SourceService.ENABLED, ofANewOne ? orNull(truth()) : truth())
                .schema();
    }
}
