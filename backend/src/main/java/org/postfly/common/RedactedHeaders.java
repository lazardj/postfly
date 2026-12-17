package org.postfly.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/**
 * The headers whose values the API does not show: those that carry a token, a cookie or a
 * signature. An event is stored and passed on with all of its headers. Only what the API answers
 * leaves these values out, so that they are not on a screen, in a screenshot or in the log of a
 * program that reads the API.
 *
 * <p>This is not a wall between the admin and the values: whoever can create a destination can have
 * an event sent to it, with every header.
 */
public final class RedactedHeaders {

    /** The environment variable that names the headers. */
    public static final String VARIABLE = "POSTFLY_REDACTED_HEADERS";

    /** In lower case: the case of a header's name makes no difference. */
    private final Set<String> names;

    private RedactedHeaders(Set<String> names) {
        this.names = names;
    }

    /**
     * Reads the setting: names of headers with commas between them. Nothing, or only spaces, means
     * that every value is shown.
     *
     * @throws InvalidRedactedHeadersException if an entry cannot be the name of a header
     */
    public static RedactedHeaders parse(String setting) {
        Set<String> names = new TreeSet<>();
        for (String part : setting == null ? new String[0] : setting.split(",")) {
            String entry = part.strip();
            if (entry.isEmpty()) {
                continue;
            }
            if (!Header.isName(entry)) {
                throw new InvalidRedactedHeadersException(
                        VARIABLE + " has an entry that cannot be the name of a header.");
            }
            names.add(entry.toLowerCase(Locale.ROOT));
        }
        return new RedactedHeaders(Set.copyOf(names));
    }

    /** Whether no header is named, so that every value is shown. */
    public boolean isEmpty() {
        return names.isEmpty();
    }

    /** The names, in lower case and in the order of the alphabet. */
    public List<String> names() {
        return List.copyOf(new TreeSet<>(names));
    }

    /** Whether the value of the header with this name is left out. */
    public boolean has(String name) {
        return name != null && names.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * The headers as the API shows them: in their order, each with its name, and with its value
     * unless the header is one of these.
     *
     * @param headers the headers of a request or of a response, or {@code null}
     * @return what to show, or {@code null} for {@code null}
     */
    public List<HeaderView> shown(List<Header> headers) {
        if (headers == null) {
            return null;
        }
        List<HeaderView> shown = new ArrayList<>(headers.size());
        for (Header header : headers) {
            boolean redacted = has(header.name());
            shown.add(new HeaderView(header.name(), redacted ? null : header.value(), redacted));
        }
        return List.copyOf(shown);
    }

    /**
     * The headers of an event as the API shows them: as {@link #shown(List)}, and without the
     * values of the headers that carry the signature which the event's source checks. Those need no
     * entry in the list. A source can check a signature in a header of any name.
     *
     * <p>If the list is empty, every value is shown, these too: that is what whoever set it to
     * nothing asked for.
     *
     * @param headers the headers of the request that brought the event, or {@code null}
     * @param signatureHeaders the names of the headers that carry the signature, in any case
     * @return what to show, or {@code null} for {@code null}
     */
    public List<HeaderView> shown(List<Header> headers, Collection<String> signatureHeaders) {
        if (isEmpty() || signatureHeaders.isEmpty()) {
            return shown(headers);
        }
        Set<String> both = new TreeSet<>(names);
        for (String name : signatureHeaders) {
            both.add(name.toLowerCase(Locale.ROOT));
        }
        return new RedactedHeaders(both).shown(headers);
    }

    /**
     * A header in an answer of the API.
     *
     * @param name the name as it was sent
     * @param value the value, or {@code null} if it is left out
     * @param redacted whether the value is left out
     */
    public record HeaderView(String name, @Nullable String value, boolean redacted) {

        /** Without the value, as {@link Header}: what is not left out can still be private. */
        @Override
        public String toString() {
            return "HeaderView[" + name + "]";
        }
    }

    @Override
    public String toString() {
        return "RedactedHeaders" + names();
    }
}
