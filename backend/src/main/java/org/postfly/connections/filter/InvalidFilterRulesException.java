package org.postfly.connections.filter;

/** Filter rules that cannot be used. The message says which rule is wrong and why. */
public class InvalidFilterRulesException extends RuntimeException {

    public InvalidFilterRulesException(String message) {
        super(message);
    }
}
