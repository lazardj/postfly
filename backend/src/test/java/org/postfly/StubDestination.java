package org.postfly;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ServerSocketFactory;
import javax.net.ssl.SSLContext;
import org.postfly.common.Header;

/**
 * A destination for tests: an HTTP server on a port of this machine that keeps the requests it gets
 * byte for byte, and answers them as the test says.
 *
 * <p>It is written on a plain socket, because the tests need what an HTTP server library does not
 * allow: answers that stop halfway, come slowly, or are not HTTP at all.
 *
 * <p>Each connection gets one request and one answer, and is closed then. Answers are given out in
 * the order of {@link #answer}. When they are used up, the answer is {@code 200} without a body.
 */
public final class StubDestination implements AutoCloseable {

    /** Writes an answer. It may wait, write in parts, or write nothing at all. */
    @FunctionalInterface
    public interface Answer {
        void write(OutputStream out) throws Exception;
    }

    /**
     * A request as it arrived.
     *
     * @param target what follows the method in the first line: the path and the query
     * @param headers the headers in the order and case they came in, one character for each byte
     * @param body the exact bytes
     */
    public record Request(String method, String target, List<Header> headers, byte[] body) {

        /** The values of every header with the name, whatever its case. */
        public List<String> values(String name) {
            return headers.stream()
                    .filter(header -> header.name().equalsIgnoreCase(name))
                    .map(Header::value)
                    .toList();
        }

        /** The value of the header, or {@code null}. Fails if the header is there twice. */
        public String header(String name) {
            List<String> values = values(name);
            if (values.size() > 1) {
                throw new AssertionError("The request has " + name + " more than once");
            }
            return values.isEmpty() ? null : values.getFirst();
        }

        /** The names of the headers, in the order they came in. */
        public List<String> names() {
            return headers.stream().map(Header::name).toList();
        }
    }

    private final ServerSocket server;
    private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
    private final AtomicInteger connections = new AtomicInteger();
    private volatile Answer toAnything;

    /** A destination that speaks plain HTTP. */
    public StubDestination() {
        this(null);
    }

    /**
     * @param tls what makes the destination speak HTTPS, with the certificate to show, or {@code
     *     null} for plain HTTP. See {@link TestCertificate}.
     */
    public StubDestination(SSLContext tls) {
        try {
            InetAddress thisMachine = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            ServerSocketFactory sockets =
                    tls == null ? ServerSocketFactory.getDefault() : tls.getServerSocketFactory();
            server = sockets.createServerSocket(0, 50, thisMachine);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Thread.ofVirtual().start(this::accept);
    }

    public int port() {
        return server.getLocalPort();
    }

    /**
     * The URL of a destination that speaks plain HTTP.
     *
     * @param pathAndQuery starts with a slash
     */
    public String url(String pathAndQuery) {
        return "http://127.0.0.1:" + port() + pathAndQuery;
    }

    /** Sets what the next requests are answered with, one answer for each. */
    public void answer(Answer... next) {
        answers.addAll(List.of(next));
    }

    /**
     * Makes the stub write this as soon as the first bytes arrive on a connection, whether they are
     * the start of an HTTP request or not. No request is kept then.
     */
    public void answerAnythingWith(Answer answer) {
        this.toAnything = answer;
    }

    /** Every request that arrived in full, oldest first. */
    public List<Request> requests() {
        return List.copyOf(requests);
    }

    /** The request, if exactly one has arrived. Fails otherwise. */
    public Request request() {
        if (requests.size() != 1) {
            throw new AssertionError("Expected one request, but there are " + requests.size());
        }
        return requests.getFirst();
    }

    /** How many connections were opened. */
    public int connections() {
        return connections.get();
    }

    /** An answer with the status and no body. */
    public static Answer status(int status) {
        return answer(status, new byte[0]);
    }

    /** An answer with the text as its body, in UTF-8. */
    public static Answer answer(int status, String body, Header... headers) {
        return answer(status, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    /**
     * @param headers the headers to send before {@code Content-Length}, which is added
     */
    public static Answer answer(int status, byte[] body, Header... headers) {
        StringBuilder head = new StringBuilder("HTTP/1.1 " + status + " Stub\r\n");
        for (Header header : headers) {
            head.append(header.name()).append(": ").append(header.value()).append("\r\n");
        }
        head.append("Content-Length: ").append(body.length).append("\r\n\r\n");
        return out -> {
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        };
    }

    /** Exactly this, one byte for each character, whether it is HTTP or not. */
    public static Answer raw(String text) {
        return out -> out.write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** No answer: the connection is closed once the request has arrived. */
    public static Answer hangUp() {
        return out -> {};
    }

    /**
     * Longer than a test waits for anything, and short enough that a test ends by itself when what
     * it checks is broken and nothing stops the waiting.
     */
    public static final Duration LONG = Duration.ofSeconds(30);

    /** No answer. The connection stays open for a {@link #LONG} time, or until the stub closes. */
    public static Answer never() {
        return out -> pause(LONG);
    }

    /** For an answer that waits before or between what it writes. */
    public static void pause(Duration time) throws InterruptedException {
        Thread.sleep(time);
    }

    private void accept() {
        while (true) {
            Socket socket;
            try {
                socket = server.accept();
            } catch (IOException e) {
                return;
            }
            connections.incrementAndGet();
            threads.add(Thread.ofVirtual().start(() -> serve(socket)));
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            Answer answer = toAnything;
            if (answer != null) {
                if (in.read() < 0) {
                    return;
                }
                answer.write(out);
                out.flush();
                // Until the other side has closed. Closing first, with bytes of it unread, would
                // reset the connection, and it might then never see what was written.
                in.transferTo(OutputStream.nullOutputStream());
                return;
            }
            Request request = read(in);
            if (request == null) {
                return;
            }
            requests.add(request);
            answer = answers.poll();
            (answer != null ? answer : status(200)).write(out);
            out.flush();
        } catch (Exception e) {
            // The other side went away, or the stub was closed. The test sees what it needs to in
            // the result of its attempt.
        } finally {
            threads.remove(Thread.currentThread());
        }
    }

    /**
     * @return the request, or {@code null} if the connection ended before all of it had come
     */
    private static Request read(InputStream in) throws IOException {
        ByteArrayOutputStream headBytes = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int next = in.read();
            if (next < 0) {
                return null;
            }
            headBytes.write(next);
            boolean wanted = next == (matched % 2 == 0 ? '\r' : '\n');
            matched = wanted ? matched + 1 : (next == '\r' ? 1 : 0);
        }
        String[] lines = headBytes.toString(StandardCharsets.ISO_8859_1).split("\r\n");
        String[] first = lines[0].split(" ");
        List<Header> headers = new ArrayList<>();
        int length = 0;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            String value = lines[i].substring(colon + 1).replaceAll("^[ \\t]+|[ \\t]+$", "");
            Header header = new Header(lines[i].substring(0, colon), value);
            headers.add(header);
            if (header.name().equalsIgnoreCase("Content-Length")) {
                length = Integer.parseInt(header.value());
            }
        }
        byte[] body = in.readNBytes(length);
        return body.length < length ? null : new Request(first[0], first[1], headers, body);
    }

    /** Closes the port and every connection that is still open. */
    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            // Closed is closed.
        }
        threads.forEach(Thread::interrupt);
    }
}
