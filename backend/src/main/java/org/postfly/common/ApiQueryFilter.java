package org.postfly.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads the query string of a request to the API, before anything asks for a parameter of the
 * request, and turns away a request whose query string cannot be read. The answer is {@code 400}.
 *
 * <p>Behind this filter, the parameters of a request are those of its query string, as {@link
 * QueryString} read them, and nothing asks the server for them any more. The server reads the
 * parameters when it is asked for one first, and what it does then is of no use to the API:
 *
 * <ul>
 *   <li>It fails on what it cannot read, such as {@code ?q=%zz} or more parameters than it counts,
 *       and it fails wherever the question came from. In a controller, that was answered as a fault
 *       of Postfly. In the CSRF check, which asks for a parameter of a request without the header,
 *       it was answered by the server and not in the form of the API. The words of that failure
 *       repeat the parameter with its value, and the value can be what someone searches for.
 *   <li>It reads the body of a form as parameters too. The API takes JSON and reads no form.
 * </ul>
 *
 * <p>Webhooks do not come through here. A webhook is stored with the query string that it came
 * with, and nothing reads its parameters.
 *
 * <p>This is not a bean on purpose: Spring Boot would put a filter bean in front of every URL. The
 * security configuration creates it for the API.
 */
public final class ApiQueryFilter extends OncePerRequestFilter {

    private final ApiErrorResolver errors;

    public ApiQueryFilter(ApiErrorResolver errors) {
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Map<String, List<String>> parameters;
        try {
            parameters = QueryString.parse(request.getQueryString());
        } catch (InvalidInputException unreadable) {
            errors.resolveException(request, response, null, unreadable);
            return;
        }
        chain.doFilter(new WithItsQueryRead(request, parameters), response);
    }

    /**
     * The request, which hands out the parameters that were read from its query string and never
     * asks the server for any.
     */
    private static final class WithItsQueryRead extends HttpServletRequestWrapper {

        private final Map<String, String[]> parameters;

        WithItsQueryRead(HttpServletRequest request, Map<String, List<String>> parameters) {
            super(request);
            Map<String, String[]> values = new LinkedHashMap<>();
            parameters.forEach((name, ofName) -> values.put(name, ofName.toArray(String[]::new)));
            this.parameters = Collections.unmodifiableMap(values);
        }

        @Override
        public String getParameter(String name) {
            String[] values = parameters.get(name);
            return values == null ? null : values[0];
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            return parameters;
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(parameters.keySet());
        }

        @Override
        public String[] getParameterValues(String name) {
            return parameters.get(name);
        }
    }
}
