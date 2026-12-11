package org.postfly.sources;

import java.util.regex.Pattern;

/**
 * The rules for a source's slug, the last part of its inbound URL ({@code /in/{slug}}): 3 to 64
 * characters, each a lowercase letter, a digit or a hyphen.
 */
public final class SourceSlug {

    public static final int MIN_LENGTH = 3;
    public static final int MAX_LENGTH = 64;

    private static final Pattern VALID =
            Pattern.compile("[a-z0-9-]{" + MIN_LENGTH + "," + MAX_LENGTH + "}");

    private SourceSlug() {}

    public static boolean isValid(String slug) {
        return slug != null && VALID.matcher(slug).matches();
    }
}
