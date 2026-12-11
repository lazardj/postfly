package org.postfly;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * A test of the whole application against a real PostgreSQL container.
 *
 * <p>Every test class with this annotation shares one application context and one database
 * container. The web UI is replaced by the small fixture in {@code src/test/resources/ui-fixture},
 * so tests do not depend on a build of the web app.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = "spring.web.resources.static-locations=classpath:/ui-fixture/")
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestData.class})
public @interface IntegrationTest {}
