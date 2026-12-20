package org.postfly.logging;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Turns the JSON log on, as Spring Boot's ECS format on the standard output, when {@code
 * POSTFLY_LOG_FORMAT} is {@code json}. Spring Boot sets up the log as soon as the settings are
 * read, before any bean is there, so this runs with the reading of the settings: every line is
 * JSON, the first ones too. Registered in {@code META-INF/spring.factories}.
 *
 * <p>A value that is no form of the log is left alone here. The log is then text, and {@link
 * LogConfig} stops the start with a message that it can write.
 */
class LogFormatPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** Spring Boot's setting of the structured log on the standard output. */
    static final String CONSOLE_FORMAT = "logging.structured.format.console";

    /** After application.yml is read, which sets {@value LogFormat#PROPERTY}. */
    static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 1;

    @Override
    public void postProcessEnvironment(
            ConfigurableEnvironment environment, SpringApplication application) {
        LogFormat format;
        try {
            format = LogFormat.parse(environment.getProperty(LogFormat.PROPERTY));
        } catch (InvalidLogFormatException e) {
            return;
        }
        if (format == LogFormat.JSON) {
            // First, so that it wins over the same setting of Spring Boot made elsewhere.
            environment
                    .getPropertySources()
                    .addFirst(
                            new MapPropertySource(
                                    "postflyLogFormat", Map.of(CONSOLE_FORMAT, "ecs")));
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
