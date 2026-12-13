package org.postfly.delivery;

/** A setting of the delivery worker has a value that the worker cannot run with. */
public class InvalidWorkerSettingException extends RuntimeException {

    private final String variable;

    /**
     * @param variable the environment variable that sets the value
     */
    InvalidWorkerSettingException(String variable, long value) {
        super(variable + " must be a whole number, 1 or more. It is " + value + ".");
        this.variable = variable;
    }

    String variable() {
        return variable;
    }
}
