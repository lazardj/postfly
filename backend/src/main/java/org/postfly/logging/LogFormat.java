package org.postfly.logging;

/** The form in which Postfly writes its log, which {@value #VARIABLE} sets. */
public enum LogFormat {

    /** A line of text for each entry, as Spring Boot writes it. */
    TEXT,

    /**
     * A JSON object on each line, in the Elastic Common Schema (ECS) as Spring Boot writes it, with
     * the ids of the {@link LogContext} as fields of their own.
     */
    JSON;

    static final String VARIABLE = "POSTFLY_LOG_FORMAT";

    /** What application.yml sets from {@value #VARIABLE}. */
    static final String PROPERTY = "postfly.log.format";

    /**
     * @param setting the value of {@value #VARIABLE}: {@code text}, {@code json}, or empty (or
     *     {@code null}) for text
     * @throws InvalidLogFormatException for any other value
     */
    static LogFormat parse(String setting) {
        String value = setting == null ? "" : setting.strip();
        return switch (value) {
            case "", "text" -> TEXT;
            case "json" -> JSON;
            // Without the value: a setting that is no format could be anything.
            default -> throw new InvalidLogFormatException(VARIABLE + " must be text or json.");
        };
    }
}
