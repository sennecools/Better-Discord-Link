package com.betterdiscordlink.console;

import com.betterdiscordlink.config.Config;
import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleRelayTest {
    static final Logger SERVER = LogManager.getLogger("net.minecraft.server.Test");
    static final Logger OWN = LogManager.getLogger("com.betterdiscordlink.bridge.Bridge");

    final List<String> lines = new CopyOnWriteArrayList<>();
    final CountDownLatch seen = new CountDownLatch(1);
    final AtomicBoolean connected = new AtomicBoolean(true);
    final Config config = new Config();
    ConsoleRelay relay;

    @BeforeAll
    static void infoRoot() {
        Configurator.setRootLevel(Level.INFO);
    }

    boolean send(String type, JsonObject data) {
        data.getAsJsonArray("lines").forEach(e -> lines.add(e.getAsString()));
        seen.countDown();
        return true;
    }

    ConsoleRelay relay() {
        relay = new ConsoleRelay(() -> config, this::send, connected::get, 20);
        return relay;
    }

    @AfterEach
    void close() {
        if (relay != null) {
            relay.close();
        }
    }

    @Test
    void staysOffByDefault() throws Exception {
        relay().start();
        SERVER.info("nothing should relay");
        assertFalse(seen.await(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void staysOffWhenModeDisabled() throws Exception {
        config.console = true;
        config.mode = "disabled";
        relay().start();
        SERVER.info("nothing should relay");
        assertFalse(seen.await(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void relaysRedactedServerLinesAndSkipsOwnAndDebug() throws Exception {
        config.console = true;
        config.mode = "hub";
        relay().start();
        SERVER.debug("debug line");
        OWN.info("own logger line");
        LogManager.getLogger("BetterDiscordLink/Hub").warn("console batch refused");
        LogManager.getLogger("BetterDiscordLink").warn("bridge warning");
        LogManager.getLogger("betterdiscordlink").warn("runtime warning");
        SERVER.info("Steve[/203.0.113.7:1] joined, code 482910");
        assertTrue(seen.await(5, TimeUnit.SECONDS));
        assertEquals(1, lines.size());
        String line = lines.get(0);
        assertTrue(line.matches("\\[\\d\\d:\\d\\d:\\d\\d INFO\\] \\[Test\\]: Steve\\[/\\[redacted-ip\\]:1\\] joined, code \\[redacted\\]"), line);
    }

    @Test
    void sendRecursionIsNotRelayed() throws Exception {
        config.console = true;
        config.mode = "hub";
        AtomicInteger batches = new AtomicInteger();
        relay = new ConsoleRelay(() -> config, (type, data) -> {
            batches.incrementAndGet();
            SERVER.info("logged while sending");
            return true;
        }, connected::get, 20);
        relay.start();
        SERVER.info("trigger");
        Thread.sleep(300);
        assertEquals(1, batches.get());
    }

    @Test
    void closeStopsRelayAndStartIsIdempotent() throws Exception {
        config.console = true;
        config.mode = "discord";
        relay().start();
        relay.start();
        relay.close();
        relay.close();
        SERVER.info("after close");
        Thread.sleep(150);
        assertTrue(lines.isEmpty());
    }

    @Test
    void waitsWhileDisconnectedThenDelivers() throws Exception {
        config.console = true;
        config.mode = "hub";
        connected.set(false);
        relay().start();
        SERVER.info("queued while offline");
        assertFalse(seen.await(150, TimeUnit.MILLISECONDS));
        connected.set(true);
        assertTrue(seen.await(5, TimeUnit.SECONDS));
        assertTrue(lines.get(0).endsWith("queued while offline"));
    }
}
