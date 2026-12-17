package org.postfly.destinations;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postfly.openapi.DeclaredSchemas;
import tools.jackson.databind.JsonNode;

/**
 * Keeps what the OpenAPI document says about the fields of a destination the same as what {@link
 * DestinationService} reads.
 */
class DestinationSchemasTests {

    private final DeclaredSchemas schemas = new DeclaredSchemas(new DestinationSchemas());

    @Test
    void newDestinationAndChangeHaveTheFieldsThatTheServiceReads() {
        assertThat(schemas.fieldsOf(DestinationSchemas.NEW)).isEqualTo(DestinationService.FIELDS);
        assertThat(schemas.fieldsOf(DestinationSchemas.CHANGE))
                .isEqualTo(DestinationService.FIELDS);
    }

    @Test
    void neitherTakesAFieldThatItDoesNotHave() {
        assertThat(schemas.takesNoOtherFields(DestinationSchemas.NEW)).isTrue();
        assertThat(schemas.takesNoOtherFields(DestinationSchemas.CHANGE)).isTrue();
    }

    @Test
    void newDestinationNeedsItsNameAndItsUrlAndAChangeNeedsNothing() {
        assertThat(schemas.requiredOf(DestinationSchemas.NEW)).containsExactly("name", "url");
        assertThat(schemas.requiredOf(DestinationSchemas.CHANGE)).isEmpty();
    }

    @Test
    void newDestinationTakesNullForWhatCanBeLeftOut() {
        assertThat(schemas.takingNull(DestinationSchemas.NEW))
                .containsExactly(
                        "headers", "maxConcurrency", "paused", "signingSecret", "timeoutMs");
    }

    @Test
    void changeTakesNullOnlyForWhatADestinationCanBeWithout() {
        assertThat(schemas.takingNull(DestinationSchemas.CHANGE))
                .containsExactly("headers", "signingSecret");
    }

    @Test
    void numbersHaveTheLimitsOfTheService() {
        for (String name : new String[] {DestinationSchemas.NEW, DestinationSchemas.CHANGE}) {
            JsonNode fields = schemas.written(name).get("properties");

            assertThat(fields.get("timeoutMs").get("minimum").intValue())
                    .isEqualTo(DestinationService.TIMEOUT_MS_MIN);
            assertThat(fields.get("timeoutMs").get("maximum").intValue())
                    .isEqualTo(DestinationService.TIMEOUT_MS_MAX);
            assertThat(fields.get("maxConcurrency").get("minimum").intValue()).isEqualTo(1);
            assertThat(fields.get("maxConcurrency").get("maximum").intValue())
                    .isEqualTo(DestinationService.MAX_CONCURRENCY_MAX);
        }
    }

    @Test
    void headerIsSetByTextAndRemovedByNull() {
        JsonNode headers =
                schemas.written(DestinationSchemas.CHANGE).get("properties").get("headers");

        assertThat(headers.toString())
                .isEqualTo(
                        "{\"type\":[\"object\",\"null\"],"
                                + "\"additionalProperties\":{\"type\":[\"string\",\"null\"]}}");
    }

    @Test
    void nothingElseIsDeclared() {
        assertThat(schemas.names()).containsExactly("DestinationChange", "NewDestination");
    }
}
