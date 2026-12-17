package org.postfly.connections;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postfly.openapi.DeclaredSchemas;
import tools.jackson.databind.JsonNode;

/**
 * Keeps what the OpenAPI document says about the fields of a connection and of a retry policy the
 * same as what {@link ConnectionService} and {@link RetryPolicy} read.
 */
class ConnectionSchemasTests {

    private final DeclaredSchemas schemas = new DeclaredSchemas(new ConnectionSchemas());

    @Test
    void newConnectionAndChangeHaveTheFieldsThatTheServiceReads() {
        assertThat(schemas.fieldsOf(ConnectionSchemas.NEW))
                .isEqualTo(ConnectionService.FIELDS_OF_A_NEW_ONE);
        assertThat(schemas.fieldsOf(ConnectionSchemas.CHANGE))
                .isEqualTo(ConnectionService.FIELDS_OF_A_CHANGE)
                .as("a connection keeps its source and its destination")
                .doesNotContain("sourceId", "destinationId");
    }

    @Test
    void neitherTakesAFieldThatItDoesNotHave() {
        assertThat(schemas.takesNoOtherFields(ConnectionSchemas.NEW)).isTrue();
        assertThat(schemas.takesNoOtherFields(ConnectionSchemas.CHANGE)).isTrue();
    }

    @Test
    void newConnectionNeedsItsSourceAndItsDestinationAndAChangeNeedsNothing() {
        assertThat(schemas.requiredOf(ConnectionSchemas.NEW))
                .containsExactly("destinationId", "sourceId");
        assertThat(schemas.requiredOf(ConnectionSchemas.CHANGE)).isEmpty();
    }

    @Test
    void newConnectionTakesNullForWhatCanBeLeftOut() {
        assertThat(schemas.takingNull(ConnectionSchemas.NEW))
                .containsExactly("enabled", "filterRules", "name", "retryPolicy");
    }

    @Test
    void changeTakesNullOnlyForWhatAConnectionCanBeWithout() {
        assertThat(schemas.takingNull(ConnectionSchemas.CHANGE))
                .containsExactly("filterRules", "name", "retryPolicy");
    }

    @Test
    void sourceAndDestinationAreNamedByTheirIds() {
        JsonNode fields = schemas.written(ConnectionSchemas.NEW).get("properties");

        assertThat(fields.get("sourceId").toString())
                .isEqualTo("{\"type\":\"string\",\"format\":\"uuid\"}");
        assertThat(fields.get("destinationId")).isEqualTo(fields.get("sourceId"));
    }

    @Test
    void rulesOfAConnectionAreAListOfRules() {
        assertThat(schemas.written(ConnectionSchemas.FILTER_RULES).toString())
                .isEqualTo(
                        "{\"type\":\"array\",\"items\":"
                                + "{\"$ref\":\"#/components/schemas/FilterRule\"}}");
        assertThat(schemas.fieldsOf(ConnectionSchemas.FILTER_RULE)).contains("op");
    }

    @Test
    void retryPolicyHasTheFieldsThatThePolicyReadsInAnAnswerAndInARequest() {
        assertThat(schemas.fieldsOf(ConnectionSchemas.RETRY_POLICY)).isEqualTo(RetryPolicy.FIELDS);
        assertThat(schemas.fieldsOf(ConnectionSchemas.NEW_RETRY_POLICY))
                .isEqualTo(RetryPolicy.FIELDS);
        assertThat(schemas.takesNoOtherFields(ConnectionSchemas.RETRY_POLICY)).isTrue();
        assertThat(schemas.takesNoOtherFields(ConnectionSchemas.NEW_RETRY_POLICY)).isTrue();
    }

    @Test
    void answerHasEveryFieldOfThePolicyAndARequestCanLeaveAnyOut() {
        assertThat(schemas.requiredOf(ConnectionSchemas.RETRY_POLICY))
                .isEqualTo(RetryPolicy.FIELDS);
        assertThat(schemas.takingNull(ConnectionSchemas.RETRY_POLICY)).isEmpty();
        assertThat(schemas.requiredOf(ConnectionSchemas.NEW_RETRY_POLICY)).isEmpty();
        assertThat(schemas.takingNull(ConnectionSchemas.NEW_RETRY_POLICY))
                .isEqualTo(RetryPolicy.FIELDS);
    }

    @Test
    void numbersOfThePolicyHaveItsLimits() {
        for (String name :
                new String[] {ConnectionSchemas.RETRY_POLICY, ConnectionSchemas.NEW_RETRY_POLICY}) {
            JsonNode fields = schemas.written(name).get("properties");

            assertThat(fields.get("maxAttempts").get("minimum").intValue()).isEqualTo(1);
            assertThat(fields.get("maxAttempts").get("maximum").intValue())
                    .isEqualTo(RetryPolicy.MAX_ATTEMPTS_LIMIT);
            assertThat(fields.get("jitter").get("minimum").intValue()).isZero();
            assertThat(fields.get("jitter").get("maximum").intValue()).isEqualTo(1);
        }
    }

    @Test
    void nothingElseIsDeclared() {
        assertThat(schemas.names())
                .containsExactly(
                        "ConnectionChange",
                        "FilterRule",
                        "FilterRules",
                        "NewConnection",
                        "NewRetryPolicy",
                        "RetryPolicy");
    }
}
