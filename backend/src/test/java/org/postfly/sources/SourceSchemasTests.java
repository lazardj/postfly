package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.postfly.openapi.DeclaredSchemas;

/**
 * Keeps what the OpenAPI document says about the fields of a source the same as what {@link
 * SourceService} reads.
 */
class SourceSchemasTests {

    private final DeclaredSchemas schemas = new DeclaredSchemas(new SourceSchemas());

    @Test
    void newSourceAndChangeHaveTheFieldsThatTheServiceReads() {
        assertThat(schemas.fieldsOf(SourceSchemas.NEW)).isEqualTo(SourceService.FIELDS);
        assertThat(schemas.fieldsOf(SourceSchemas.CHANGE)).isEqualTo(SourceService.FIELDS);
    }

    @Test
    void neitherTakesAFieldThatItDoesNotHave() {
        assertThat(schemas.takesNoOtherFields(SourceSchemas.NEW)).isTrue();
        assertThat(schemas.takesNoOtherFields(SourceSchemas.CHANGE)).isTrue();
    }

    @Test
    void newSourceNeedsItsNameAndItsVerifierAndAChangeNeedsNothing() {
        assertThat(schemas.requiredOf(SourceSchemas.NEW)).containsExactly("name", "verifier");
        assertThat(schemas.requiredOf(SourceSchemas.CHANGE)).isEmpty();
    }

    @Test
    void newSourceTakesNullForWhatCanBeLeftOut() {
        assertThat(schemas.takingNull(SourceSchemas.NEW))
                .containsExactly(
                        "dedupeHeader",
                        "dedupeMode",
                        "enabled",
                        "secret",
                        "slug",
                        "verifierConfig");
    }

    @Test
    void changeTakesNullOnlyForWhatASourceCanBeWithout() {
        assertThat(schemas.takingNull(SourceSchemas.CHANGE))
                .containsExactly("dedupeHeader", "secret", "verifierConfig");
    }

    @Test
    void dedupeModesAreTheOnesOfTheCodeAsTheApiWritesThem() {
        assertThat(schemas.wordsOf(SourceSchemas.DEDUPE_MODE))
                .isEqualTo(Arrays.stream(DedupeMode.values()).map(DedupeMode::dbValue).toList())
                .contains("provider_id", "header");
    }

    @Test
    void optionsOfAVerifierAreAnObjectWithAnyFields() {
        assertThat(schemas.written(SourceSchemas.VERIFIER_CONFIG).toString())
                .isEqualTo("{\"type\":\"object\",\"additionalProperties\":true}");
    }

    @Test
    void nothingElseIsDeclared() {
        assertThat(schemas.names())
                .containsExactly("DedupeMode", "NewSource", "SourceChange", "VerifierConfig");
    }
}
