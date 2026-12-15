package org.postfly.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns away a request to the API whose body is larger than {@link #MAX_BYTES}, before anything
 * reads that body. The answer is {@code 413}.
 *
 * <p>Without it, nothing limits what a request makes Postfly read into memory, and some of the API
 * is open to anyone: the sign-in and the setup.
 *
 * <p>Webhooks have a limit of their own, which is a setting. They do not come through here.
 *
 * <p>This is not a bean on purpose: Spring Boot would put a filter bean in front of every URL. The
 * security configuration creates it for the API.
 */
public final class ApiBodyLimitFilter extends OncePerRequestFilter {

    /** The largest body that the API reads, in bytes: 1 MiB. Its bodies are small JSON texts. */
    public static final int MAX_BYTES = 1024 * 1024;

    /** The body of the request is larger than the API reads. */
    public static final String TOO_LARGE = "body_too_large";

    static final String TOO_LARGE_MESSAGE =
            "The request body is too large. The API reads up to 1 MiB.";

    private final ApiErrorResolver errors;

    public ApiBodyLimitFilter(ApiErrorResolver errors) {
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BYTES) {
            refuse(request, response);
            return;
        }
        if (declared >= 0) {
            // The server reads no more of a body than the request says it has.
            chain.doFilter(request, response);
            return;
        }
        // The request does not say how long its body is, if it has one. So the body is read
        // here, as far as it may go. One byte more is enough to see that it is too long.
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) {
            refuse(request, response);
            return;
        }
        chain.doFilter(new WithItsBodyRead(request, body), response);
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response) {
        errors.resolveException(
                request,
                response,
                null,
                new ApiException(HttpStatus.CONTENT_TOO_LARGE, TOO_LARGE, TOO_LARGE_MESSAGE));
    }

    /** The request, which hands out the body that was read from it already. */
    private static final class WithItsBodyRead extends HttpServletRequestWrapper {

        private final byte[] body;

        WithItsBodyRead(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            return new InMemory(body);
        }

        @Override
        public BufferedReader getReader() throws UnsupportedEncodingException {
            return new BufferedReader(new InputStreamReader(new InMemory(body), charset()));
        }

        /** As a servlet container reads a body whose request names no charset: as ISO-8859-1. */
        private Charset charset() throws UnsupportedEncodingException {
            String name = getCharacterEncoding();
            if (name == null) {
                return StandardCharsets.ISO_8859_1;
            }
            try {
                return Charset.forName(name);
            } catch (IllegalArgumentException e) {
                throw new UnsupportedEncodingException(name);
            }
        }
    }

    private static final class InMemory extends ServletInputStream {

        private final ByteArrayInputStream bytes;

        InMemory(byte[] body) {
            this.bytes = new ByteArrayInputStream(body);
        }

        @Override
        public int read() {
            return bytes.read();
        }

        @Override
        public int read(byte[] target, int offset, int length) {
            return bytes.read(target, offset, length);
        }

        @Override
        public int available() {
            return bytes.available();
        }

        @Override
        public boolean isFinished() {
            return bytes.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener listener) {
            throw new UnsupportedOperationException("The body is in memory. Read it at once.");
        }
    }
}
