package org.postfly.events;

import java.util.List;
import org.postfly.common.Header;

/**
 * The headers of an event, without the rest of it.
 *
 * @param headers every request header, in the order and case it was sent
 */
public record EventHeaders(List<Header> headers) {}
