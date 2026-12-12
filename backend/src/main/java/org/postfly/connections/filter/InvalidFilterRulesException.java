package org.postfly.connections.filter;

import org.postfly.common.InvalidInputException;

/** Filter rules that cannot be used. The message says which rule is wrong and why. */
public class InvalidFilterRulesException extends InvalidInputException {

    public InvalidFilterRulesException(String message) {
        super("filterRules", message);
    }
}
