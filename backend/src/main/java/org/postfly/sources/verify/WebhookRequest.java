package org.postfly.sources.verify;

import java.util.List;
import java.util.Optional;
import org.postfly.common.Header;

/**
 * The parts of a received webhook that a verifier works with.
 *
 * @param headers every request header, in the order and case it was sent
 * @param body the exact bytes of the request body. Treat the array as read-only.
 */
public record WebhookRequest(List<Header> headers, byte[] body) {

    /** The first value of the header, looked up without regard to case. */
    public Optional<String> header(String name) {
        return headers.stream()
                .filter(header -> header.name().equalsIgnoreCase(name))
                .map(Header::value)
                .findFirst();
    }

    /** Every value of the header, in the order sent, looked up without regard to case. */
    public List<String> headerValues(String name) {
        return headers.stream()
                .filter(header -> header.name().equalsIgnoreCase(name))
                .map(Header::value)
                .toList();
    }
}
