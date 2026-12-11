package org.postfly.config;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Serves the web UI, a Next.js static export, from the same origin as the API.
 *
 * <p>The export has one HTML file per route and no single-page fallback, so a clean URL maps to its
 * own file: {@code /} to {@code index.html} and {@code /events} to {@code events.html}. A path with
 * no file is a real 404, answered by {@link UiNotFoundResolver}.
 */
@Configuration(proxyBeanMethods = false)
class StaticUiConfig implements WebMvcConfigurer {

    private final String[] locations;

    StaticUiConfig(
            @Value("${spring.web.resources.static-locations:classpath:/static/}")
                    String[] locations) {
        this.locations =
                Arrays.stream(locations)
                        .map(location -> location.endsWith("/") ? location : location + "/")
                        .toArray(String[]::new);
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Next.js names these files after their content, so a browser can keep them for good.
        registry.addResourceHandler("/_next/static/**")
                .addResourceLocations(
                        Arrays.stream(locations)
                                .map(location -> location + "_next/static/")
                                .toArray(String[]::new))
                .setCacheControl(
                        CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());

        // Everything else keeps its name between releases, so a browser must revalidate it.
        registry.addResourceHandler("/**")
                .addResourceLocations(locations)
                .setCacheControl(CacheControl.noCache())
                .resourceChain(true)
                .addResolver(new CleanUrlResolver());
    }

    /** Resolves {@code /}, {@code /events} and {@code /events/} to the export's HTML files. */
    static class CleanUrlResolver extends PathResourceResolver {

        @Override
        protected Resource getResource(String resourcePath, Resource location) throws IOException {
            if (BackendPaths.contains(resourcePath)) {
                return null;
            }
            String path =
                    resourcePath.endsWith("/")
                            ? resourcePath.substring(0, resourcePath.length() - 1)
                            : resourcePath;
            if (path.isEmpty()) {
                return super.getResource("index.html", location);
            }
            Resource exact = super.getResource(path, location);
            return exact != null ? exact : super.getResource(path + ".html", location);
        }
    }
}
