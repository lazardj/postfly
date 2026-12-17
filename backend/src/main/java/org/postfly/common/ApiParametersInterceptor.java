package org.postfly.common;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Refuses a request to the API that has a query parameter which its URL does not take, before the
 * handler of the request runs. The answer is {@code 400}.
 *
 * <p>A URL takes the query parameters that its handler declares for the OpenAPI document, with
 * {@code @Parameter(in = QUERY)} on the method, and no others. Most declare none. So the API takes
 * what its document names, a handler that reads no parameters needs no check of its own, and one
 * that is added later refuses them from the start.
 *
 * <p>Without this, a parameter that a URL knew nothing of was passed over, and the answer looked as
 * if the parameter had counted: a replay with {@code connectionIds} in the query string, where the
 * body was meant, went through every connection.
 *
 * <p>A handler that takes parameters reads them with {@link QueryParams}, which holds each value
 * against what it is for.
 */
final class ApiParametersInterceptor implements HandlerInterceptor {

    private final Map<Method, Set<String>> declared = new ConcurrentHashMap<>();

    /**
     * @throws InvalidInputException if the request has a parameter that the handler does not
     *     declare, or one of those that it declares more than once
     */
    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        // What is no method of a controller is a file, or nothing at all, and answers as that.
        if (handler instanceof HandlerMethod method) {
            Set<String> taken =
                    declared.computeIfAbsent(
                            method.getMethod(), ApiParametersInterceptor::declaredBy);
            if (taken.isEmpty()) {
                QueryParams.takesNone(request);
            } else {
                QueryParams.of(request, taken);
            }
        }
        return true;
    }

    /** The names of the query parameters that the method declares for the document. */
    static Set<String> declaredBy(Method method) {
        Set<String> names = new TreeSet<>();
        for (Parameter parameter : method.getAnnotationsByType(Parameter.class)) {
            if (parameter.in() == ParameterIn.QUERY) {
                names.add(parameter.name());
            }
        }
        return names;
    }
}
