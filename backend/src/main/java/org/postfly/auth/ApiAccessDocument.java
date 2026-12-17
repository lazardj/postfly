package org.postfly.auth;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem.HttpMethod;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * What the OpenAPI document says about who gets in. It goes by the lists that {@link
 * SecurityConfig} goes by, so that the document cannot say something else than the checks do.
 *
 * <p>A request gets in one of two ways. A browser sends the cookie of its session, and with a
 * request that changes something also the CSRF token. A program sends an API key and needs neither.
 * The document has each way as a list of what it takes, and an operation names the ways that it can
 * be asked.
 */
@Component
class ApiAccessDocument implements OpenApiCustomizer {

    static final String SESSION = "session";
    static final String CSRF_TOKEN = "csrfToken";
    static final String API_KEY = "apiKey";

    /** What Spring Security lets through without a CSRF token: the methods that only read. */
    private static final Set<HttpMethod> READS =
            Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE);

    private static final PathPattern FOR_USERS_ONLY =
            PathPatternParser.defaultInstance.parse(SecurityConfig.FOR_USERS_ONLY);

    @Override
    public void customise(OpenAPI document) {
        if (document.getComponents() == null) {
            document.setComponents(new Components());
        }
        document.getComponents()
                .addSecuritySchemes(
                        SESSION,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE)
                                .name(SessionCookie.NAME)
                                .description(
                                        "The cookie of a sign-in. /api/auth/login and"
                                                + " /api/auth/setup set it."))
                .addSecuritySchemes(
                        CSRF_TOKEN,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name(SecurityConfig.CSRF_HEADER)
                                .description(
                                        "The value of the cookie "
                                                + SecurityConfig.CSRF_COOKIE
                                                + ", sent back in this header. The API sets the"
                                                + " cookie with any answer to a browser that does"
                                                + " not have it."))
                .addSecuritySchemes(
                        API_KEY,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .description(
                                        "An API key, for a program. A request with a key is"
                                                + " answered by its key alone."));
        if (document.getPaths() == null) {
            return;
        }
        document.getPaths()
                .forEach((path, item) ->
                        item.readOperationsMap()
                                .forEach((method, operation) ->
                                        operation.setSecurity(waysIn(path, method))));
    }

    /**
     * The ways in which an operation can be asked. A request has to have everything that one of
     * them names. An empty list is for what anyone can ask.
     */
    static List<SecurityRequirement> waysIn(String path, HttpMethod method) {
        boolean changes = !READS.contains(method);
        SecurityRequirement byKey = new SecurityRequirement().addList(API_KEY);
        if (List.of(SecurityConfig.PUBLIC_API).contains(path)) {
            // Nobody has to be signed in. A change still takes the CSRF token, or a key in its
            // place, as everywhere.
            return changes
                    ? List.of(new SecurityRequirement().addList(CSRF_TOKEN), byKey)
                    : List.of();
        }
        SecurityRequirement bySession = new SecurityRequirement().addList(SESSION);
        if (changes) {
            bySession.addList(CSRF_TOKEN);
        }
        if (FOR_USERS_ONLY.matches(PathContainer.parsePath(path))) {
            return List.of(bySession);
        }
        return List.of(bySession, byKey);
    }
}
