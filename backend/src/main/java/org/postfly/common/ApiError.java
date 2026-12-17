package org.postfly.common;

import java.util.Map;

/**
 * The body of every error response of the API:
 *
 * <pre>{"error": {"code": "invalid_input", "message": "...", "details": {"field": "email"}}}</pre>
 *
 * <ul>
 *   <li>{@code code} names the kind of error, for a program: it stays the same from release to
 *       release.
 *   <li>{@code message} says what is wrong, for a person. It is safe to show.
 *   <li>{@code details} holds what else a client can use, and what that is depends on the code. It
 *       is always an object, and empty when there is nothing to add.
 * </ul>
 */
public record ApiError(Body error) {

    /** The input cannot be used. The details name the field, if the problem is in one field. */
    public static final String INVALID_INPUT = "invalid_input";

    /** The body of the request is missing or cannot be read. */
    public static final String INVALID_BODY = "invalid_body";

    /** The request comes from nobody who is signed in. */
    public static final String UNAUTHENTICATED = "unauthenticated";

    /** The request has no CSRF token, or not the one of its cookie. */
    public static final String CSRF_TOKEN_INVALID = "csrf_token_invalid";

    /** There is no such thing: nothing at this URL, or nothing with this id. */
    public static final String NOT_FOUND = "not_found";

    /** Postfly failed. Its log says how. */
    public static final String INTERNAL_ERROR = "internal_error";

    /** The name in the details of the field that is wrong. */
    public static final String FIELD = "field";

    public record Body(String code, String message, Map<String, Object> details) {

        public Body {
            details = details == null ? Map.of() : Map.copyOf(details);
        }
    }

    public static ApiError of(String code, String message) {
        return new ApiError(new Body(code, message, Map.of()));
    }

    public static ApiError of(String code, String message, Map<String, Object> details) {
        return new ApiError(new Body(code, message, details));
    }
}
