package org.postfly.retention;

/** A setting of how long Postfly keeps events has a value that Postfly cannot go by. */
public class InvalidRetentionSettingException extends RuntimeException {

    private final String variable;

    /**
     * @param variable the environment variable that sets the value
     */
    InvalidRetentionSettingException(String variable, String message) {
        super(message);
        this.variable = variable;
    }

    String variable() {
        return variable;
    }
}
