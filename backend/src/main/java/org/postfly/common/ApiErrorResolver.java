package org.postfly.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.DisconnectedClientHelper;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * Answers every failure of a request to {@code /api/**} in the one form of {@link ApiError}. Other
 * paths are left alone.
 *
 * <p>A filter in front of the API that fails hands its failure to this class as well, so that the
 * answer has the same form although no controller was reached.
 *
 * <p>Only an exception of Postfly's own that is written for the person who made the request lends
 * its message to the answer: {@link InvalidInputException} and {@link ApiException}. The words of
 * every other exception stay out of it, because they can repeat parts of the request or of the
 * database. A failure that is Postfly's fault is logged here, and the answer says only that there
 * was one.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiErrorResolver implements HandlerExceptionResolver {

    static final String INVALID_BODY_MESSAGE =
            "The request body is missing, or it is not JSON of the form that this URL takes.";
    static final String INTERNAL_ERROR_MESSAGE =
            "Postfly could not do this, because of a fault of its own. Its log says more.";

    /** What to say about the failures that Spring finds itself, by the status it gives them. */
    private static final Map<Integer, String> MESSAGES =
            Map.of(
                    404, "The API has nothing at this URL.",
                    405, "This URL does not take requests with this method.",
                    406, "The API answers with JSON. Ask for application/json, or for anything.",
                    415, "Send the body as JSON, with the header Content-Type: application/json.");

    private static final String OTHER_MESSAGE = "The request cannot be used as it is.";

    private static final Logger log = LoggerFactory.getLogger(ApiErrorResolver.class);

    private final ApiErrorWriter writer;

    public ApiErrorResolver(ApiErrorWriter writer) {
        this.writer = writer;
    }

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception exception) {
        if (!isOfTheApi(request)) {
            return null;
        }
        if (DisconnectedClientHelper.isClientDisconnectedException(exception)) {
            // Whoever asked has hung up. Nobody is left to answer, and nothing went wrong here.
            return new ModelAndView();
        }
        Answer answer = answerTo(exception);
        if (answer.status().is5xxServerError()) {
            logFault(request, exception);
        }
        if (!response.isCommitted()) {
            try {
                response.resetBuffer();
                answer.headers()
                        .forEach((name, values) ->
                                values.forEach(value -> response.addHeader(name, value)));
                writer.write(response, answer.status(), answer.error());
            } catch (IOException e) {
                // The connection broke while the answer was written. Nobody is left to tell.
            }
        }
        return new ModelAndView();
    }

    private static boolean isOfTheApi(HttpServletRequest request) {
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return path.equals("/api") || path.startsWith("/api/");
    }

    private record Answer(HttpStatusCode status, HttpHeaders headers, ApiError error) {}

    private static Answer answerTo(Exception exception) {
        return switch (exception) {
            case InvalidInputException invalid ->
                    new Answer(
                            HttpStatus.BAD_REQUEST,
                            HttpHeaders.EMPTY,
                            ApiError.of(
                                    ApiError.INVALID_INPUT,
                                    invalid.getMessage(),
                                    invalid.field() == null
                                            ? Map.of()
                                            : Map.of(ApiError.FIELD, invalid.field())));
            case ApiException refused ->
                    new Answer(
                            refused.status(),
                            headersOf(refused),
                            ApiError.of(refused.code(), refused.getMessage(), refused.details()));
            case HttpMessageNotReadableException unreadable -> answerTo(unreadable);
            case MethodArgumentTypeMismatchException mismatch -> answerTo(mismatch);
            case ErrorResponse found when !found.getStatusCode().is5xxServerError() ->
                    new Answer(
                            found.getStatusCode(),
                            found.getHeaders(),
                            ApiError.of(
                                    codeOf(found.getStatusCode()),
                                    MESSAGES.getOrDefault(
                                            found.getStatusCode().value(), OTHER_MESSAGE)));
            default ->
                    new Answer(
                            HttpStatus.INTERNAL_SERVER_ERROR,
                            HttpHeaders.EMPTY,
                            ApiError.of(ApiError.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE));
        };
    }

    /**
     * A body that cannot be read into the class of its handler. One that has a field which the
     * class does not have is answered as {@link JsonFields} answers it for a body that is read
     * field by field: with the name of the field, and with the names that the URL takes. Nothing
     * else of what Jackson says gets into an answer.
     */
    private static Answer answerTo(HttpMessageNotReadableException unreadable) {
        if (unreadable.getCause() instanceof UnrecognizedPropertyException unknown
                && unknown.getKnownPropertyIds() != null) {
            List<String> taken =
                    unknown.getKnownPropertyIds().stream().map(String::valueOf).toList();
            return answerTo(JsonFields.notTaken(unknown.getPropertyName(), taken));
        }
        return new Answer(
                HttpStatus.BAD_REQUEST,
                HttpHeaders.EMPTY,
                ApiError.of(ApiError.INVALID_BODY, INVALID_BODY_MESSAGE));
    }

    /**
     * A value in the URL is not of the kind that the URL takes, for example an id that is no id. In
     * the path, it names nothing that exists. In the query, it is a value that cannot be used. The
     * value itself stays out of the answer.
     */
    private static Answer answerTo(MethodArgumentTypeMismatchException mismatch) {
        if (mismatch.getParameter().hasParameterAnnotation(PathVariable.class)) {
            return new Answer(
                    HttpStatus.NOT_FOUND,
                    HttpHeaders.EMPTY,
                    ApiError.of(ApiError.NOT_FOUND, MESSAGES.get(404)));
        }
        String name = mismatch.getName();
        return new Answer(
                HttpStatus.BAD_REQUEST,
                HttpHeaders.EMPTY,
                ApiError.of(
                        ApiError.INVALID_INPUT,
                        "The value of %s cannot be used.".formatted(name),
                        Map.of(ApiError.FIELD, name)));
    }

    private static HttpHeaders headersOf(ApiException refused) {
        HttpHeaders headers = new HttpHeaders();
        refused.headers().forEach(headers::add);
        return headers;
    }

    /** The name of the status in lower case: {@code not_found}, {@code method_not_allowed}. */
    private static String codeOf(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known == null ? "error" : known.name().toLowerCase(Locale.ROOT);
    }

    private static void logFault(HttpServletRequest request, Exception exception) {
        // The URI as it was sent, still encoded, so that it cannot break the line of the log.
        String method = request.getMethod();
        String uri = request.getRequestURI();
        if (Faults.isOfTheDatabase(exception)) {
            log.error("{} {} failed. The database failed: {}", method, uri, Faults.kind(exception));
        } else {
            log.error("{} {} failed, by a fault in Postfly", method, uri, exception);
        }
    }
}
