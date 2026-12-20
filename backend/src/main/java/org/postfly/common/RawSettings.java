package org.postfly.common;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;

/**
 * Settings that are read as they are, and not through {@code application.yml} like the others.
 * Spring looks for placeholders in a value that takes that way. A secret with <code>${...}</code>
 * or <code>#{...}</code> in it would then become another value without a word, or stop the start
 * with an error message that shows it.
 */
public final class RawSettings {

    private RawSettings() {}

    /**
     * The value of a variable as the first source of the environment that has it gives it, or
     * {@code null} if none has it.
     */
    public static String read(ConfigurableEnvironment environment, String name) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            Object value = source.getProperty(name);
            if (value != null) {
                return value.toString();
            }
        }
        return null;
    }
}
