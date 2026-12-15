package org.postfly.auth;

/** The list of reverse proxies in the settings has an entry that cannot be used. */
public class InvalidTrustedProxiesException extends RuntimeException {

    public InvalidTrustedProxiesException(String message) {
        super(message);
    }
}
