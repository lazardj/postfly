package org.postfly.openapi;

import io.swagger.v3.oas.models.media.Schema;
import java.util.Map;

/**
 * The schemas that a feature adds to the OpenAPI document, for what no class of its own stands for.
 * Every bean of this type is asked when the document is written.
 *
 * <p>A feature names its schemas here and points at them where they are used: at a request body
 * with {@code @RequestBody(content = @Content(schema = @Schema(ref = ...)))}, at a field of an
 * answer with {@code @Schema(ref = ...)}.
 */
public interface ApiSchemas {

    /**
     * @return the schemas by the names that the document has them under. A name is in the document
     *     once, so two features cannot use the same one.
     */
    Map<String, Schema<?>> schemas();
}
