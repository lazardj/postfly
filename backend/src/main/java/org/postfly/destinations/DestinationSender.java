package org.postfly.destinations;

import java.util.Optional;

/**
 * What sends the requests to destinations, as far as the settings of a destination need it.
 *
 * <p>The sender knows which URLs and which headers it can make a request with. The settings ask it
 * when they are saved, so that a mistake shows then, and not later as deliveries that fail. The
 * rules are the same ones that every delivery attempt goes by, because they are the same code.
 */
public interface DestinationSender {

    /**
     * Says whether a request can be made for the URL. It does not say whether Postfly may send
     * there: that is decided when a request is sent, by the addresses that the host has then.
     *
     * @return what is wrong with the URL, as a sentence for whoever entered it, or empty if there
     *     is nothing wrong
     */
    Optional<String> problemWithUrl(String url);

    /**
     * Says whether a destination's own headers can be sent.
     *
     * @param json the headers as they are kept: a JSON object with a text for each header name
     * @return what is wrong with them, as a sentence for whoever entered them, or empty if there is
     *     nothing wrong. It can name a header, and never has the value of one.
     */
    Optional<String> problemWithHeaders(byte[] json);

    /**
     * Sends one test request to the destination, as it is set up right now, and waits for the
     * answer. The request carries no event, and nothing of it is stored.
     *
     * @return what came of it. Every way it can go is a result.
     */
    TestResult sendTest(Destination destination);
}
