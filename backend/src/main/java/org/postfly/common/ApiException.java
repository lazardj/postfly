package org.postfly.common;

import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * The API cannot do what a request asks for, and the reason is the request or the state of things,
 * not a fault. The message is written for the person who made the request: it says what is wrong,
 * and it is safe to show.
 *
 * <p>For a value that cannot be used there is {@link InvalidInputException}.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> details;
    private final Map<String, String> headers;

    /**
     * @param status the status of the response, a 4xx one
     * @param code the kind of error, as {@link ApiError} describes it
     */
    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(
            HttpStatus status, String code, String message, Map<String, Object> details) {
        this(status, code, message, details, Map.of());
    }

    /**
     * @param headers headers that the response gets on top of its own, by name. For example {@code
     *     Retry-After}, for an answer that says when to ask again.
     */
    public ApiException(
            HttpStatus status,
            String code,
            String message,
            Map<String, Object> details,
            Map<String, String> headers) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = Map.copyOf(details);
        this.headers = Map.copyOf(headers);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }

    public Map<String, String> headers() {
        return headers;
    }
}
