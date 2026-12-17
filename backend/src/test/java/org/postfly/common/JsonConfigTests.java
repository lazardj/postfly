package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

/** What {@link JsonConfig} changes about reading JSON into a class, and what it leaves. */
class JsonConfigTests {

    record Named(String name) {}

    record Counted(int count, boolean on, List<String> words) {}

    private final JsonMapper json = withTheSetting();

    private static JsonMapper withTheSetting() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new JsonConfig().textIsNotMadeOfOtherValues().customize(builder);
        return builder.build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"5", "-1", "0", "1.5", "1e3", "true", "false"})
    void valueOfAnotherKindIsNoText(String value) {
        assertThatThrownBy(() -> json.readValue("{\"name\": %s}".formatted(value), Named.class))
                .isInstanceOf(MismatchedInputException.class);
    }

    /** Why the setting is there. */
    @Test
    void mapperWithoutTheSettingReadsANumberAsItsDigits() {
        JsonMapper plain = JsonMapper.builder().build();

        assertThat(plain.readValue("{\"name\": 5}", Named.class).name()).isEqualTo("5");
        assertThat(plain.readValue("{\"name\": true}", Named.class).name()).isEqualTo("true");
    }

    @ParameterizedTest
    @ValueSource(strings = {"5", "true", "", " ", "null", "ci"})
    void textIsReadAsItIsWhateverItSpells(String text) {
        assertThat(json.readValue("{\"name\": \"%s\"}".formatted(text), Named.class).name())
                .isEqualTo(text);
    }

    @Test
    void textThatIsNotThereIsNull() {
        assertThat(json.readValue("{\"name\": null}", Named.class).name()).isNull();
        assertThat(json.readValue("{}", Named.class).name()).isNull();
    }

    @Test
    void otherKindsAreReadAsTheyWere() {
        Counted read =
                json.readValue(
                        "{\"count\": 5, \"on\": true, \"words\": [\"a\", \"b\"]}", Counted.class);

        assertThat(read).isEqualTo(new Counted(5, true, List.of("a", "b")));
    }

    @Test
    void textInsideAListIsHeldToTheSame() {
        assertThatThrownBy(() -> json.readValue("{\"words\": [\"a\", 5]}", Counted.class))
                .isInstanceOf(MismatchedInputException.class);
    }
}
