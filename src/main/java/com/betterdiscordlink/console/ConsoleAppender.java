package com.betterdiscordlink.console;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Log4j appender that formats events and hands them to the buffer without ever blocking or throwing. */
final class ConsoleAppender extends AbstractAppender {
    private static final String MOD_LOGGER = "betterdiscordlink";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ConsoleBuffer buffer;
    private final BooleanSupplier suppressed;

    ConsoleAppender(String name, ConsoleBuffer buffer, BooleanSupplier suppressed) {
        super(name, null, null, true, Property.EMPTY_ARRAY);
        this.buffer = Objects.requireNonNull(buffer, "buffer");
        this.suppressed = Objects.requireNonNull(suppressed, "suppressed");
    }

    @Override
    public void append(LogEvent event) {
        try {
            if (suppressed.getAsBoolean() || !event.getLevel().isMoreSpecificThan(Level.INFO)) {
                return;
            }
            String logger = event.getLoggerName();
            if (logger != null && (logger.startsWith("com.betterdiscordlink")
                    || logger.regionMatches(true, 0, MOD_LOGGER, 0, MOD_LOGGER.length()))) {
                return;
            }
            buffer.accept(format(event, logger));
        } catch (RuntimeException e) {
            error("Console relay failed to process a log event", event, e);
        }
    }

    private static String format(LogEvent event, String logger) {
        StringBuilder line = new StringBuilder(160)
                .append('[').append(TIME.format(Instant.ofEpochMilli(event.getInstant().getEpochMillisecond())))
                .append(' ').append(event.getLevel().name()).append("] ");
        if (logger != null && !logger.isEmpty()) {
            line.append('[').append(logger, logger.lastIndexOf('.') + 1, logger.length()).append("]: ");
        }
        line.append(event.getMessage().getFormattedMessage());
        Throwable thrown = event.getThrown();
        if (thrown != null) {
            line.append('\n').append(thrown);
        }
        return line.toString();
    }
}
