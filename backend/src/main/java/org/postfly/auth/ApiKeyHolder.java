package org.postfly.auth;

import java.util.UUID;

/**
 * The program that a request comes from, known by the API key that it sent. It is to a request with
 * a key what {@link SignedIn} is to a request of a browser.
 *
 * @param keyId the id of the key
 * @param name what the key is called
 */
public record ApiKeyHolder(UUID keyId, String name) {}
