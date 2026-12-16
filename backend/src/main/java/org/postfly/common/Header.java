package org.postfly.common;

import java.util.regex.Pattern;

/**
 * One HTTP header, with its name in the case it was sent in. A request or response is a list of
 * these, because order matters and a name can repeat.
 *
 * <p>{@link #toString()} leaves the value out: headers carry tokens and signatures, and those must
 * not reach the logs.
 */
public record Header(String name, String value) {

    /** The longest name that Postfly lets someone enter. HTTP itself sets no limit. */
    public static final int NAME_MAX = 100;

    /** What HTTP calls a token (RFC 9110): letters, digits and a few signs, without spaces. */
    private static final Pattern NAME =
            Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1," + NAME_MAX + "}");

    /**
     * Whether the text can be the name of a header, for a name that someone enters: of the
     * characters that HTTP allows in one, and no longer than {@value #NAME_MAX}.
     */
    public static boolean isName(String text) {
        return text != null && NAME.matcher(text).matches();
    }

    @Override
    public String toString() {
        return "Header[" + name + "]";
    }
}
