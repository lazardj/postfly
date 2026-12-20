package org.postfly;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.postfly.openapi.DocumentCheckConfiguration;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * A test of the whole application against a real PostgreSQL container.
 *
 * <p>Every test class with this annotation shares one application context and one database
 * container. The web UI is replaced by the small fixture in {@code src/test/resources/ui-fixture},
 * so tests do not depend on a build of the web app.
 *
 * <p>The delivery worker is off, so that nothing is sent unless a test sends it: a test of the
 * worker starts one of its own.
 *
 * <p>Every request that a test sends to the API through {@code MockMvc} is held against the OpenAPI
 * document, with its answer ({@link DocumentCheckConfiguration}).
 *
 * <p>The application also listens on a random port ({@code @LocalServerPort}), for tests that must
 * go through the real HTTP server. Such a test cannot run in a rolled-back transaction, because the
 * server would not see its rows; it cleans up with {@link TestData#deleteEverything}.
 *
 * <p>The metrics are those of a real instance, at {@code /actuator/prometheus}: Spring Boot's tests
 * would otherwise keep them in memory only.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.web.resources.static-locations=classpath:/ui-fixture/",
            "postfly.worker.enabled=false"
        })
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import({TestcontainersConfiguration.class, TestData.class, DocumentCheckConfiguration.class})
public @interface IntegrationTest {}
