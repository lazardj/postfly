package org.postfly.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Takes the ids of the {@link LogContext} away before and after every request. A thread of the
 * server serves one request after the other, and the ids of one must not go with the lines of the
 * next. A bean, so that Spring Boot puts it in front of every URL, and the first of all filters.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class LogContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        LogContext.clear();
        try {
            chain.doFilter(request, response);
        } finally {
            LogContext.clear();
        }
    }
}
