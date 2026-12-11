package org.postfly;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends the exact bytes of an HTTP request over a socket, for tests that need control an HTTP
 * client does not give: the order and case of headers, repeated headers, bytes that are not ASCII.
 */
public final class RawHttp {

    private RawHttp() {}

    /**
     * @param request the whole request. It must contain {@code Connection: close}, so the server
     *     ends the response by closing the connection.
     */
    public static Response send(int port, byte[] request) throws IOException {
        return new Response(exchange(port, request, false));
    }

    /**
     * Sends the bytes and then closes the sending side of the connection, as a sender does that
     * goes away in the middle of a request.
     *
     * @return what the server answered before it closed the connection, which may be nothing
     */
    public static String sendAndHangUp(int port, byte[] request) throws IOException {
        return exchange(port, request, true);
    }

    private static String exchange(int port, byte[] request, boolean hangUp) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write(request);
            out.flush();
            if (hangUp) {
                socket.shutdownOutput();
            }
            byte[] response = socket.getInputStream().readAllBytes();
            return new String(response, StandardCharsets.ISO_8859_1);
        }
    }

    /** Text is encoded as ISO-8859-1, one byte per character, as HTTP headers are. */
    public static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    /**
     * @param text the whole response, one character per byte
     */
    public record Response(String text) {

        public int status() {
            Matcher matcher = Pattern.compile("^HTTP/1\\.1 (\\d{3})").matcher(text);
            if (!matcher.find()) {
                throw new IllegalStateException("Not an HTTP response: " + text);
            }
            return Integer.parseInt(matcher.group(1));
        }

        /** The value of a response header, or {@code null}. */
        public String header(String name) {
            Matcher matcher =
                    Pattern.compile(
                                    "^" + Pattern.quote(name) + ":\\s*(.*?)\\s*$",
                                    Pattern.MULTILINE | Pattern.CASE_INSENSITIVE)
                            .matcher(text.substring(0, Math.max(0, text.indexOf("\r\n\r\n"))));
            return matcher.find() ? matcher.group(1) : null;
        }
    }
}
