package org.postfly.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Answers an unknown UI path with the export's own {@code 404.html} and status 404.
 *
 * <p>Backend paths are left alone, and so is everything when the export has no 404 page (for
 * example when the backend runs without a UI build); Spring's default handling takes over then.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class UiNotFoundResolver implements HandlerExceptionResolver {

    private final ResourceLoader resourceLoader;
    private final String[] locations;

    UiNotFoundResolver(
            ResourceLoader resourceLoader,
            @Value("${spring.web.resources.static-locations:classpath:/static/}")
                    String[] locations) {
        this.resourceLoader = resourceLoader;
        this.locations = locations;
    }

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception exception) {
        if (!(exception instanceof NoResourceFoundException)) {
            return null;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        Resource page = BackendPaths.contains(path) ? null : notFoundPage();
        if (page == null) {
            return null;
        }
        response.setStatus(HttpStatus.NOT_FOUND.value());
        response.setContentType(MediaType.TEXT_HTML_VALUE);
        response.setCharacterEncoding("UTF-8");
        try (InputStream in = page.getInputStream()) {
            in.transferTo(response.getOutputStream());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ModelAndView();
    }

    private Resource notFoundPage() {
        for (String location : locations) {
            String base = location.endsWith("/") ? location : location + "/";
            Resource page = resourceLoader.getResource(base + "404.html");
            if (page.isReadable()) {
                return page;
            }
        }
        return null;
    }
}
