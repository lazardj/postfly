package org.postfly.destinations.guard;

/** Builds guards for the tests of other packages, which cannot reach the guard's constructor. */
public final class TestGuards {

    private TestGuards() {}

    /**
     * A guard without an allowlist.
     *
     * @param allowPrivate whether it lets requests go to addresses that are not on the internet
     * @param resolver what it looks host names up with, in place of the operating system
     */
    public static DestinationGuard guard(boolean allowPrivate, HostResolver resolver) {
        return new DestinationGuard(allowPrivate, Allowlist.parse(""), resolver);
    }
}
