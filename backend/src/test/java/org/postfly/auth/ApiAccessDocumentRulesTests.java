package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem.HttpMethod;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The ways in that {@link ApiAccessDocument} writes for a path and a method. */
class ApiAccessDocumentRulesTests {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
                    GET    | /api/sources              | [{session=[]}, {apiKey=[]}]
                    HEAD   | /api/sources              | [{session=[]}, {apiKey=[]}]
                    GET    | /api/events/{id}/body     | [{session=[]}, {apiKey=[]}]
                    POST   | /api/sources              | [{session=[], csrfToken=[]}, {apiKey=[]}]
                    PATCH  | /api/sources/{id}         | [{session=[], csrfToken=[]}, {apiKey=[]}]
                    PUT    | /api/sources/{id}         | [{session=[], csrfToken=[]}, {apiKey=[]}]
                    DELETE | /api/sources/{id}         | [{session=[], csrfToken=[]}, {apiKey=[]}]
                    GET    | /api/api-keys             | [{session=[]}]
                    POST   | /api/api-keys             | [{session=[], csrfToken=[]}]
                    DELETE | /api/api-keys/{id}        | [{session=[], csrfToken=[]}]
                    GET    | /api/api-keys/{id}/more   | [{session=[]}]
                    GET    | /api/api-keys-of-another  | [{session=[]}, {apiKey=[]}]
                    GET    | /api/auth/session         | []
                    POST   | /api/auth/login           | [{csrfToken=[]}, {apiKey=[]}]
                    POST   | /api/auth/logout          | [{csrfToken=[]}, {apiKey=[]}]
                    POST   | /api/auth/setup           | [{csrfToken=[]}, {apiKey=[]}]
                    GET    | /api/auth/session/more    | [{session=[]}, {apiKey=[]}]
                    GET    | /api/auth/other           | [{session=[]}, {apiKey=[]}]
                    """)
    void waysInAreTheOnesOfTheSecurityRules(String method, String path, String ways) {
        List<SecurityRequirement> written =
                ApiAccessDocument.waysIn(path, HttpMethod.valueOf(method));

        // A way in is a map. Its own toString() is that of the class, not that of a map.
        List<Map<String, List<String>>> plain = new ArrayList<>();
        written.forEach(way -> plain.add(new LinkedHashMap<>(way)));
        assertThat(plain.toString()).isEqualTo(ways);
    }

    @Test
    void documentWithoutPathsGetsTheSchemesAndNothingElse() {
        OpenAPI document = new OpenAPI();

        new ApiAccessDocument().customise(document);

        assertThat(document.getComponents().getSecuritySchemes())
                .containsOnlyKeys("session", "csrfToken", "apiKey");
        assertThat(document.getPaths()).isNull();
    }
}
