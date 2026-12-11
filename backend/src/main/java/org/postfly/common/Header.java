package org.postfly.common;

/**
 * One HTTP header, with its name in the case it was sent in. A request or response is a list of
 * these, because order matters and a name can repeat.
 *
 * <p>{@link #toString()} leaves the value out: headers carry tokens and signatures, and those must
 * not reach the logs.
 */
public record Header(String name, String value) {

    @Override
    public String toString() {
        return "Header[" + name + "]";
    }
}
