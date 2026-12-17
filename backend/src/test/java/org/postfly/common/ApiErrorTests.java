package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

class ApiErrorTests {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void errorWithNothingToAddHasEmptyDetails() {
        assertThat(json.writeValueAsString(ApiError.of("not_found", "Nothing is here.")))
                .isEqualTo(
                        "{\"error\":{\"code\":\"not_found\",\"message\":\"Nothing is here.\","
                                + "\"details\":{}}}");
        assertThat(new ApiError.Body("not_found", "Nothing is here.", null).details()).isEmpty();
    }

    @Test
    void detailsAreWrittenAsAnObject() {
        assertThat(
                        json.writeValueAsString(
                                ApiError.of(
                                        "invalid_input", "Enter a name.", Map.of("field", "name"))))
                .isEqualTo(
                        "{\"error\":{\"code\":\"invalid_input\",\"message\":\"Enter a name.\","
                                + "\"details\":{\"field\":\"name\"}}}");
    }

    @Test
    void detailsCannotBeChangedAfterwards() {
        Map<String, Object> given = new HashMap<>(Map.of("field", "name"));
        ApiError error = ApiError.of("invalid_input", "Enter a name.", given);
        ApiException refusal =
                new ApiException(HttpStatus.CONFLICT, "in_use", "It is in use.", given);

        given.put("field", "changed");

        assertThat(error.error().details()).containsExactly(Map.entry("field", "name"));
        assertThat(refusal.details()).containsExactly(Map.entry("field", "name"));
        assertThatThrownBy(() -> error.error().details().put("more", 1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void refusalWithoutDetailsHasEmptyOnes() {
        ApiException refusal = new ApiException(HttpStatus.CONFLICT, "in_use", "It is in use.");

        assertThat(refusal.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refusal.code()).isEqualTo("in_use");
        assertThat(refusal).hasMessage("It is in use.");
        assertThat(refusal.details()).isEmpty();
    }
}
