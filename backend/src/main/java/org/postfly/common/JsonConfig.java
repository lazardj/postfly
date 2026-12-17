package org.postfly.common;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/** How the application reads the JSON of a request into a class. */
@Configuration(proxyBeanMethods = false)
class JsonConfig {

    /**
     * A text in a request has to be a text. Left alone, Jackson reads a number or {@code true} in
     * the place of one as its digits or its word, so that {@code {"name": 5}} would name something
     * "5". No value of a request is turned into another kind: {@link JsonFields} holds that for the
     * bodies that are read field by field, and this holds it for the ones that are read into a
     * record. Such a body is answered as one that cannot be read.
     */
    @Bean
    JsonMapperBuilderCustomizer textIsNotMadeOfOtherValues() {
        return builder ->
                builder.withCoercionConfig(
                        LogicalType.Textual,
                        text ->
                                text.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                                        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                                        .setCoercion(
                                                CoercionInputShape.Boolean, CoercionAction.Fail));
    }

    /**
     * A field that the class does not have fails the reading. Left alone, Jackson skips it, so that
     * a request which misspells a field would be answered as if the field had worked. {@link
     * JsonFields} holds that for the bodies that are read field by field, and {@link
     * ApiErrorResolver} answers both in the same words.
     */
    @Bean
    JsonMapperBuilderCustomizer fieldThatAClassDoesNotHaveIsRefused() {
        return builder -> builder.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
}
