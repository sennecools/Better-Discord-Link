package com.betterdiscordlink.console;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.google.gson.JsonObject;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Optional (default off) relay of the server console to the bridge as redacted console.batch frames. */
public final class ConsoleRelay implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger("com.betterdiscordlink.console");
    private static final AtomicInteger IDS = new AtomicInteger();
    private static final int QUEUE_CAPACITY = 2_000;
    private static final int MAX_BATCHES_PER_TICK = 10;
    private static final long FLUSH_INTERVAL_MILLIS = 1_000;
    private static final long CLOSE_WAIT_MILLIS = 1_500;

    private final Supplier<Config> config;
    private final BiPredicate<String, JsonObject> sender;
    private final BooleanSupplier connected;
    private final long flushIntervalMillis;
    private final ThreadLocal<Boolean> dispatching = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private ConsoleBuffer buffer;
    private ConsoleAppender appender;
    private LoggerContext context;
    private ScheduledExecutorService scheduler;
    private boolean failing;

    public ConsoleRelay(Bridge bridge) {
        this(Objects.requireNonNull(bridge, "bridge")::config, bridge::send, bridge::connected, FLUSH_INTERVAL_MILLIS);
    }

    ConsoleRelay(Supplier<Config> config, BiPredicate<String, JsonObject> sender, BooleanSupplier connected, long flushIntervalMillis) {
        this.config = Objects.requireNonNull(config, "config");
        this.sender = Objects.requireNonNull(sender, "sender");
        this.connected = Objects.requireNonNull(connected, "connected");
        this.flushIntervalMillis = flushIntervalMillis;
    }

    public synchronized void start() {
        if (appender != null) {
            return;
        }
        Config current = config.get();
        if (current == null || !current.console || "disabled".equalsIgnoreCase(current.mode)) {
            return;
        }
        if (!(LogManager.getContext(false) instanceof LoggerContext loggerContext)) {
            LOGGER.warn("Console relay is enabled but Log4j core is unavailable; console lines will not be relayed");
            return;
        }
        ConsoleBuffer newBuffer = new ConsoleBuffer(Redactor.forConfig(current), QUEUE_CAPACITY);
        ConsoleAppender newAppender = new ConsoleAppender("BetterDiscordLinkConsole-" + IDS.incrementAndGet(), newBuffer, dispatching::get);
        newAppender.start();
        Configuration configuration = loggerContext.getConfiguration();
        configuration.addAppender(newAppender);
        configuration.getRootLogger().addAppender(newAppender, Level.INFO, null);
        loggerContext.updateLoggers();

        buffer = newBuffer;
        appender = newAppender;
        context = loggerContext;
        scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "BDL-ConsoleRelay");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::tick, flushIntervalMillis, flushIntervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void close() {
        if (appender == null) {
            return;
        }
        Configuration configuration = context.getConfiguration();
        configuration.getRootLogger().removeAppender(appender.getName());
        configuration.getAppenders().remove(appender.getName());
        context.updateLoggers();
        appender.stop();
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(CLOSE_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
        appender = null;
        scheduler = null;
        context = null;
        buffer = null;
    }

    private void tick() {
        dispatching.set(Boolean.TRUE);
        try {
            if (connected.getAsBoolean()) {
                buffer.flush(sender, MAX_BATCHES_PER_TICK);
            }
            failing = false;
        } catch (RuntimeException e) {
            if (!failing) {
                failing = true;
                LOGGER.warn("Console relay failed to send a batch; retrying on the next tick", e);
            }
        } finally {
            dispatching.set(Boolean.FALSE);
        }
    }
}
