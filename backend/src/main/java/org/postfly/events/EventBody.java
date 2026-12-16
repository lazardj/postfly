package org.postfly.events;

/**
 * The body of an event, without the rest of it.
 *
 * @param bytes the exact bytes that were received. This is the array that was read and not a copy:
 *     treat it as read-only.
 * @param contentType what the request said the body is, or {@code null}
 */
public record EventBody(byte[] bytes, String contentType) {

    /** Without the bytes. */
    @Override
    public String toString() {
        return "EventBody[bytes=%d]".formatted(bytes.length);
    }
}
