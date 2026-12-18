package org.postfly.instance;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * The address at which Postfly is reached from outside: what the sender of a webhook has before
 * {@code /in/} and the slug of a source. Postfly cannot know it by itself. Behind a reverse proxy a
 * request arrives at another address than the one that its sender used.
 *
 * <p>Postfly only shows this address, so that the URL of a source can be copied whole. It sends
 * nothing to it and holds no request against it.
 */
public final class PublicUrl {

    public static final String VARIABLE = "POSTFLY_PUBLIC_URL";

    private final String value;

    private PublicUrl(String value) {
        this.value = value;
    }

    /**
     * Reads the setting.
     *
     * @throws InvalidPublicUrlException if it is not the address of a web server. The message says
     *     what is wrong and never repeats the setting: an address can have a password in it.
     */
    public static PublicUrl parse(String setting) {
        String text = setting == null ? "" : setting.strip();
        if (text.isEmpty()) {
            throw refused("is empty");
        }
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            throw refused("is not an address that can be read");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw refused("does not start with http:// or https://");
        }
        if (uri.getRawUserInfo() != null) {
            throw refused("has a user name or a password in it");
        }
        if (uri.getHost() == null || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw refused("has no host name and port that can be used");
        }
        if (uri.getRawQuery() != null) {
            throw refused("has a query string, the part from the \"?\" on");
        }
        if (uri.getRawFragment() != null) {
            throw refused("has a fragment, the part from the \"#\" on");
        }
        return new PublicUrl(text.replaceAll("/+$", ""));
    }

    private static InvalidPublicUrlException refused(String what) {
        return new InvalidPublicUrlException("%s %s.".formatted(VARIABLE, what));
    }

    /** The address, without a slash at its end. */
    public String value() {
        return value;
    }

    @Override
    public String toString() {
        return value;
    }
}
