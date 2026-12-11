package org.postfly.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DedupeModeTests {

    @ParameterizedTest
    @EnumSource(DedupeMode.class)
    void everyModeIsFoundByItsDatabaseValue(DedupeMode mode) {
        assertThat(DedupeMode.fromDbValue(mode.dbValue())).isEqualTo(mode);
    }

    @Test
    void usesTheValuesFromTheSchema() {
        assertThat(DedupeMode.values())
                .extracting(DedupeMode::dbValue)
                .containsExactly("provider_id", "body_hash", "header", "none");
    }

    @Test
    void rejectsAnUnknownValue() {
        assertThatThrownBy(() -> DedupeMode.fromDbValue("sometimes"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown dedupe mode: sometimes");
    }
}
