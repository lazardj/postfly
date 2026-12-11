package org.postfly.config;

import java.util.Set;

/** The URL prefixes that belong to the backend and must never be answered by the static UI. */
final class BackendPaths {

    private static final Set<String> PREFIXES = Set.of("api", "in", "actuator");

    private BackendPaths() {}

    /** Whether the path (with or without a leading slash) is at or below a backend prefix. */
    static boolean contains(String path) {
        String relative = path.startsWith("/") ? path.substring(1) : path;
        int slash = relative.indexOf('/');
        return PREFIXES.contains(slash < 0 ? relative : relative.substring(0, slash));
    }
}
