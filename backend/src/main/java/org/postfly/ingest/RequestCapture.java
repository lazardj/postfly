package org.postfly.ingest;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import org.postfly.common.Header;

/** Copies a servlet request into a {@link ReceivedRequest} without changing anything. */
final class RequestCapture {

    private RequestCapture() {}

    /**
     * Reads the request body as the bytes that were sent. It reads the stream directly and never
     * asks for request parameters, because that would make the server parse a form body and the
     * original bytes would be gone.
     *
     * @return the body, or {@code null} if it is longer than {@code maxBytes}. In that case the
     *     rest of the body is not read.
     */
    static byte[] readBody(HttpServletRequest request, int maxBytes) throws IOException {
        if (request.getContentLengthLong() > maxBytes) {
            return null;
        }
        // One byte more than allowed is enough to notice a body that is too long, also when the
        // sender did not declare its length.
        int limit = (int) Math.min((long) maxBytes + 1, Integer.MAX_VALUE);
        byte[] body = request.getInputStream().readNBytes(limit);
        return body.length > maxBytes ? null : body;
    }

    static ReceivedRequest capture(HttpServletRequest request, byte[] body) {
        HttpServletRequest original = unwrap(request);
        return new ReceivedRequest(
                original.getMethod(),
                original.getRequestURI(),
                original.getQueryString(),
                headers(original),
                body,
                original.getHeader("Content-Type"));
    }

    /**
     * Every header with its name in the case it was sent in. Headers come in the order of their
     * first appearance; the values of a repeated header follow each other in the order sent.
     *
     * <p>A value has one character for each byte that was sent (ISO-8859-1), which is how the
     * server reads headers. Text that a sender put into a header as UTF-8 therefore shows as its
     * single bytes, and encoding the value as ISO-8859-1 again gives back the bytes that were sent.
     */
    private static List<Header> headers(HttpServletRequest request) {
        List<Header> headers = new ArrayList<>();
        Enumeration<String> names = request.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            Enumeration<String> values = request.getHeaders(name);
            while (values.hasMoreElements()) {
                headers.add(new Header(name, values.nextElement()));
            }
        }
        return Collections.unmodifiableList(headers);
    }

    /**
     * The request as the server made it, without the wrappers that filters put around it. Spring
     * Security's wrapper refuses to return header values with bytes it finds suspicious, which
     * includes ordinary UTF-8 text. Webhook headers are stored as data, so they are read as sent.
     */
    private static HttpServletRequest unwrap(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            current = wrapper.getRequest();
        }
        return current instanceof HttpServletRequest original ? original : request;
    }
}
