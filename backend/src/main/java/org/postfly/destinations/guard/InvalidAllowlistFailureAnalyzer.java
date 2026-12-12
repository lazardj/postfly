package org.postfly.destinations.guard;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns an allowlist that cannot be used into a short startup message that says how to write one,
 * instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
class InvalidAllowlistFailureAnalyzer extends AbstractFailureAnalyzer<InvalidAllowlistException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidAllowlistException cause) {
        String action =
                """
                Set %s to the destinations that Postfly may send to, with commas between them, \
                or leave it empty to set no such limit. An entry is one of:

                    hooks.example.com    a host name
                    *.example.com        every name under a domain
                    192.0.2.7            an IP address
                    10.20.0.0/16         a block of IP addresses\
                """
                        .formatted(Allowlist.VARIABLE);
        return new FailureAnalysis(cause.getMessage(), action, cause);
    }
}
