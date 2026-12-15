package org.postfly.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Makes a request that came through a reverse proxy look like the request that the client sent to
 * the proxy: it comes from the client's address, and it is an HTTPS request if that is how the
 * client reached the proxy. The cookies of the API are {@code Secure} for such a request.
 *
 * <p>This happens only for a request that comes from one of the {@link TrustedProxies}. From anyone
 * else, the headers are not read.
 *
 * <p>The headers of the request stay as they came. That is why Postfly does this itself and only
 * for the API: the server's own way of reading these headers rewrites them in every request, and a
 * webhook is stored and passed on with the headers that it came with.
 *
 * <p>This is not a bean on purpose: Spring Boot would put a filter bean in front of every URL.
 * {@link SecurityConfig} creates it.
 */
final class ForwardedRequestFilter extends OncePerRequestFilter {

    static final String FORWARDED_FOR = "X-Forwarded-For";
    static final String FORWARDED_PROTO = "X-Forwarded-Proto";

    private final TrustedProxies proxies;

    ForwardedRequestFilter(TrustedProxies proxies) {
        this.proxies = proxies;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String peer = request.getRemoteAddr();
        if (!proxies.has(peer)) {
            chain.doFilter(request, response);
            return;
        }
        String client = proxies.clientOf(peer, Collections.list(request.getHeaders(FORWARDED_FOR)));
        chain.doFilter(new ThroughAProxy(request, client, cameOverHttps(request)), response);
    }

    private static boolean cameOverHttps(HttpServletRequest request) {
        String protocols = request.getHeader(FORWARDED_PROTO);
        if (protocols == null) {
            // The proxy does not say. Then the request counts as it reached Postfly.
            return request.isSecure();
        }
        // If more than one proxy added its word, the first is of the one that the client reached.
        String ofTheClient = protocols.split(",", -1)[0].strip();
        return ofTheClient.equalsIgnoreCase("https");
    }

    /** The request, with what the proxy said in place of what the server saw. */
    private static final class ThroughAProxy extends HttpServletRequestWrapper {

        private final String client;
        private final boolean https;

        ThroughAProxy(HttpServletRequest request, String client, boolean https) {
            super(request);
            this.client = client;
            this.https = https;
        }

        @Override
        public String getRemoteAddr() {
            return client;
        }

        /** The address again: Postfly never looks up the name of a client. */
        @Override
        public String getRemoteHost() {
            return client;
        }

        @Override
        public boolean isSecure() {
            return https;
        }

        @Override
        public String getScheme() {
            return https ? "https" : "http";
        }
    }
}
