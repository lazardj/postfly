package org.postfly.auth;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a list of reverse proxies that cannot be used into a short startup message that says how to
 * write one, instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidTrustedProxiesFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidTrustedProxiesException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidTrustedProxiesException cause) {
        String action =
                """
                Set %s to the addresses of the reverse proxies in front of Postfly, with commas \
                between them, or leave it empty if Postfly is reached directly. An entry is one of:

                    127.0.0.1         an IP address
                    172.16.0.0/12     a block of IP addresses
                    fd00::/8          the same, for IPv6

                A host name cannot be used: Postfly goes by the address that a request comes from.\
                """
                        .formatted(TrustedProxies.VARIABLE);
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
