package org.postfly.auth;

import java.util.UUID;

/**
 * Who a request comes from, once it is known. A controller gets it with
 * {@code @AuthenticationPrincipal}.
 *
 * @param userId the id of the user
 * @param email what the user signs in with
 * @param sessionId the session that the request belongs to
 */
public record SignedIn(UUID userId, String email, UUID sessionId) {}
