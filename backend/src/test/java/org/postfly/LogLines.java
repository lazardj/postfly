package org.postfly;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.LoggerFactory;

/**
 * The lines that Postfly logs while it is open, of every thread, each with its log context: the ids
 * that the JSON log shows as fields of their own ({@code org.postfly.logging.LogContext}).
 */
public final class LogLines implements AutoCloseable {

    private static final Duration SOON = Duration.ofSeconds(15);

    /**
     * @param context the log context of the thread that logged the line, when it logged it
     */
    public record Line(String message, Map<String, String> context) {}

    private final List<Line> lines = new CopyOnWriteArrayList<>();
    private final Collector collector = new Collector();

    private LogLines() {}

    /** Collects the lines from now on, until {@link #close()}. */
    public static LogLines open() {
        LogLines opened = new LogLines();
        opened.collector.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
        opened.collector.start();
        root().addAppender(opened.collector);
        return opened;
    }

    /** The log context of the first line whose message has the text, which it waits for. */
    public Map<String, String> contextOf(String text) {
        long deadline = System.nanoTime() + SOON.toNanos();
        while (true) {
            for (Line line : lines) {
                if (line.message().contains(text)) {
                    return line.context();
                }
            }
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError(
                        "No line has \""
                                + text
                                + "\". The lines: "
                                + lines.stream().map(Line::message).toList());
            }
            LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
        }
    }

    @Override
    public void close() {
        root().detachAppender(collector);
        collector.stop();
    }

    private static Logger root() {
        return (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    }

    private final class Collector extends AppenderBase<ILoggingEvent> {

        @Override
        protected void append(ILoggingEvent event) {
            // Read here, on the thread that logs: an event reads the context of the thread that
            // asks for it first.
            lines.add(new Line(event.getFormattedMessage(), Map.copyOf(event.getMDCPropertyMap())));
        }
    }
}
