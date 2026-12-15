package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayTest {
    private FakeScheduler scheduler;
    private FakeConnector connector;
    private FakeLimits limits;
    private List<String> events;
    private List<JsonObject> eventData;
    private double random;
    private Gateway gateway;

    @BeforeEach
    void setUp() {
        scheduler = new FakeScheduler();
        connector = new FakeConnector();
        limits = new FakeLimits();
        events = new ArrayList<>();
        eventData = new ArrayList<>();
        random = 0.5;
        gateway = new Gateway("Bot secret-token", (type, data) -> {
            events.add(type);
            eventData.add(data);
        }, limits, null, connector, scheduler, () -> random);
    }

    @Test
    void identifiesAfterHelloWithIntentsAndJitteredHeartbeat() {
        FakeSocket socket = open();
        hello(socket, 40_000);
        JsonObject identify = socket.last();
        assertEquals(2, identify.get("op").getAsInt());
        JsonObject d = identify.getAsJsonObject("d");
        assertEquals("secret-token", d.get("token").getAsString());
        assertEquals(1 | 2 | 4 | 512 | 32768, d.get("intents").getAsInt());

        scheduler.advance(19_999);
        assertEquals(1, socket.sent.size());
        scheduler.advance(1);
        assertEquals(1, socket.last().get("op").getAsInt());
        assertTrue(socket.last().get("d").isJsonNull());
    }

    @Test
    void readyMarksConnectedTracksSequenceAndDispatchesEvents() {
        FakeSocket socket = readySession();
        assertTrue(gateway.connected());
        socket.receive("{\"op\":0,\"s\":5,\"t\":\"MESSAGE_CREATE\",\"d\":{\"content\":\"hi\"}}");
        scheduler.runDue();
        assertEquals(List.of("READY", "MESSAGE_CREATE"), events);
        assertEquals("hi", eventData.get(1).get("content").getAsString());

        socket.receive("{\"op\":1,\"d\":null}");
        scheduler.runDue();
        assertEquals(1, socket.last().get("op").getAsInt());
        assertEquals(5, socket.last().get("d").getAsInt());
    }

    @Test
    void missingAckClosesResumablyAndResumesOnResumeUrl() {
        FakeSocket socket = readySession();
        scheduler.advance(20_000);
        assertEquals(1, socket.last().get("op").getAsInt());
        scheduler.advance(40_000);

        assertEquals(Gateway.RESUMABLE_CLOSE, socket.closeCode);
        assertFalse(gateway.connected());
        assertEquals(Gateway.DISCONNECTED, events.get(events.size() - 1));
        assertEquals(2, connector.uris.size());
        assertEquals(URI.create("wss://resume.discord.gg/?v=10&encoding=json"), connector.uris.get(1));

        FakeSocket next = connector.sockets.get(1);
        hello(next, 40_000);
        JsonObject resume = next.last();
        assertEquals(6, resume.get("op").getAsInt());
        assertEquals("session-1", resume.getAsJsonObject("d").get("session_id").getAsString());
        assertEquals(1, resume.getAsJsonObject("d").get("seq").getAsInt());

        next.receive("{\"op\":0,\"s\":2,\"t\":\"RESUMED\",\"d\":null}");
        scheduler.runDue();
        assertTrue(gateway.connected());
        assertEquals("RESUMED", events.get(events.size() - 1));
    }

    @Test
    void ackKeepsHeartbeatAlive() {
        FakeSocket socket = readySession();
        for (int i = 0; i < 3; i++) {
            scheduler.advance(i == 0 ? 20_000 : 40_000);
            socket.receive("{\"op\":11}");
            scheduler.runDue();
        }
        assertNull(socket.closeCode);
        assertEquals(1, connector.uris.size());
    }

    @Test
    void reconnectOpcodeResumesImmediately() {
        FakeSocket socket = readySession();
        socket.receive("{\"op\":7,\"d\":null}");
        scheduler.runDue();
        assertEquals(Gateway.RESUMABLE_CLOSE, socket.closeCode);
        assertEquals(2, connector.uris.size());
        hello(connector.sockets.get(1), 40_000);
        assertEquals(6, connector.sockets.get(1).last().get("op").getAsInt());
    }

    @Test
    void nonResumableInvalidSessionReidentifiesThroughLimitCheckWithSpacing() {
        FakeSocket socket = readySession();
        random = 0.0;
        socket.receive("{\"op\":9,\"d\":false}");
        scheduler.runDue();
        assertFalse(gateway.connected());
        assertEquals(Gateway.DISCONNECTED, events.get(events.size() - 1));
        assertEquals(Gateway.RESUMABLE_CLOSE, socket.closeCode);

        scheduler.advance(999);
        assertEquals(1, connector.uris.size());
        scheduler.advance(1);
        assertEquals(2, limits.calls);
        FakeSocket next = connector.sockets.get(1);
        hello(next, 40_000);
        assertTrue(next.sent.stream().noneMatch(p -> p.get("op").getAsInt() == 2), "identify must respect the 5.5s spacing");
        scheduler.advance(4_500);
        assertEquals(2, next.last().get("op").getAsInt());
    }

    @Test
    void resumableInvalidSessionWithoutSessionReconnectsFresh() {
        FakeSocket socket = open();
        hello(socket, 40_000);
        random = 0.0;
        socket.receive("{\"op\":9,\"d\":true}");
        scheduler.advance(1_000);
        assertEquals(Gateway.RESUMABLE_CLOSE, socket.closeCode);
        assertEquals(2, limits.calls);
        assertEquals(2, connector.uris.size());
    }

    @Test
    void resumeSkipsSessionStartLimitCheck() {
        FakeSocket socket = readySession();
        socket.receive("{\"op\":7}");
        scheduler.runDue();
        hello(connector.sockets.get(1), 40_000);
        assertEquals(6, connector.sockets.get(1).last().get("op").getAsInt());
        assertEquals(1, limits.calls);
    }

    @Test
    void exhaustedSessionStartLimitWaitsForReset() {
        limits.remaining = 0;
        limits.resetAfter = 30_000;
        gateway.start();
        scheduler.runDue();
        assertTrue(connector.uris.isEmpty());
        limits.remaining = 5;
        scheduler.advance(29_999);
        assertEquals(1, limits.calls);
        scheduler.advance(1);
        assertEquals(2, limits.calls);
        assertEquals(1, connector.uris.size());
    }

    @Test
    void connectsToUrlFromGatewayBot() {
        limits.url = "wss://gateway-test.discord.gg/";
        gateway.start();
        scheduler.runDue();
        assertEquals(URI.create("wss://gateway-test.discord.gg/?v=10&encoding=json"), connector.uris.get(0));
    }

    @Test
    void rejectedTokenOnGatewayBotIsFatal() {
        JsonObject body = JsonParser.parseString("{\"code\":0,\"message\":\"401: Unauthorized\"}").getAsJsonObject();
        limits.error = new DiscordRest.DiscordRestException("GET /gateway/bot", 401, body);
        gateway.start();
        scheduler.advance(600_000);
        assertEquals(1, limits.calls);
        assertTrue(connector.uris.isEmpty());
    }

    @Test
    void failingGatewayBotBacksOffBounded() {
        limits.error = new java.io.IOException("down");
        gateway.start();
        scheduler.runDue();
        scheduler.advance(750);
        assertEquals(2, limits.calls);
        scheduler.advance(600_000);
        assertTrue(limits.calls < 25, "retries must back off, got " + limits.calls);
        limits.error = null;
        scheduler.advance(60_000);
        assertEquals(1, connector.uris.size());
    }

    @Test
    void malformedGatewayBotBodyRetries() {
        limits.raw = JsonParser.parseString("{\"url\":\"wss://x\"}");
        gateway.start();
        scheduler.runDue();
        assertTrue(connector.uris.isEmpty());
        limits.raw = null;
        scheduler.advance(1_000);
        assertEquals(1, connector.uris.size());
    }

    @Test
    void closeClosesOwnedRestClientOnly() {
        boolean[] closedRest = {false};
        Gateway owning = new Gateway("token", (t, d) -> { }, limits, () -> closedRest[0] = true, connector, scheduler, () -> 0.5);
        owning.close();
        assertTrue(closedRest[0]);
        assertThrows(NullPointerException.class, () -> new Gateway("token", (t, d) -> { }, (DiscordRest) null));
    }

    @Test
    void resumableInvalidSessionResumes() {
        FakeSocket socket = readySession();
        random = 1.0;
        socket.receive("{\"op\":9,\"d\":true}");
        scheduler.advance(5_000);
        assertEquals(6, socket.last().get("op").getAsInt());
    }

    @Test
    void fatalCloseStopsReconnecting() {
        FakeSocket socket = readySession();
        socket.events.closed(4014, "Disallowed intents");
        scheduler.advance(600_000);
        assertFalse(gateway.connected());
        assertEquals(1, connector.uris.size());
        assertEquals(Gateway.DISCONNECTED, events.get(events.size() - 1));
    }

    @Test
    void sessionTimeoutCloseReidentifiesOnDefaultGateway() {
        FakeSocket socket = readySession();
        socket.events.closed(4009, "Session timed out");
        scheduler.advance(1_000);
        assertEquals(Gateway.DEFAULT_URI, connector.uris.get(1));
        hello(connector.sockets.get(1), 40_000);
        scheduler.advance(Gateway.IDENTIFY_SPACING_MS);
        assertEquals(2, connector.sockets.get(1).last().get("op").getAsInt());
    }

    @Test
    void transientCloseResumesWithBackoff() {
        FakeSocket socket = readySession();
        socket.events.closed(1006, "");
        scheduler.runDue();
        assertEquals(1, connector.uris.size());
        scheduler.advance(750);
        assertEquals(2, connector.uris.size());
        assertEquals(URI.create("wss://resume.discord.gg/?v=10&encoding=json"), connector.uris.get(1));
    }

    @Test
    void connectFailureBacksOffExponentially() {
        connector.fail = true;
        gateway.start();
        scheduler.runDue();
        scheduler.advance(750);
        assertEquals(2, connector.uris.size());
        scheduler.advance(1_499);
        assertEquals(2, connector.uris.size());
        scheduler.advance(1);
        assertEquals(3, connector.uris.size());
        assertTrue(events.isEmpty());
    }

    @Test
    void missingHelloReconnects() {
        open();
        scheduler.advance(Gateway.HELLO_TIMEOUT_MS);
        assertEquals(Gateway.RESUMABLE_CLOSE, connector.sockets.get(0).closeCode);
        scheduler.advance(1_000);
        assertEquals(2, connector.uris.size());
    }

    @Test
    void closeSendsNormalCloseAndStopsEverything() {
        FakeSocket socket = readySession();
        int before = events.size();
        gateway.close();
        scheduler.runDue();
        assertEquals(1000, socket.closeCode);
        assertFalse(gateway.connected());
        assertTrue(scheduler.shutdown);
        socket.receive("{\"op\":0,\"s\":9,\"t\":\"MESSAGE_CREATE\",\"d\":{}}");
        socket.events.closed(1006, "");
        scheduler.advance(600_000);
        assertEquals(before, events.size());
        assertEquals(1, connector.uris.size());
    }

    @Test
    void staleSocketEventsAreIgnored() {
        FakeSocket socket = readySession();
        socket.receive("{\"op\":7}");
        scheduler.runDue();
        socket.receive("{\"op\":0,\"s\":99,\"t\":\"MESSAGE_CREATE\",\"d\":{}}");
        socket.events.closed(4000, "");
        scheduler.runDue();
        assertEquals(2, connector.uris.size());
        assertFalse(events.contains("MESSAGE_CREATE"));
    }

    @Test
    void handlerExceptionDoesNotBreakGateway() {
        gateway = new Gateway("token", (type, data) -> {
            throw new IllegalStateException("boom");
        }, limits, null, connector, scheduler, () -> random);
        FakeSocket socket = readySession();
        assertTrue(gateway.connected());
        assertNull(socket.closeCode);
    }

    @Test
    void malformedPayloadReconnects() {
        FakeSocket socket = readySession();
        socket.receive("not json");
        scheduler.runDue();
        assertEquals(Gateway.RESUMABLE_CLOSE, socket.closeCode);
        scheduler.advance(1_000);
        assertEquals(2, connector.uris.size());
    }

    @Test
    void blankTokenRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Gateway("Bot  ", (t, d) -> { }, limits, null, connector, scheduler, () -> 0));
    }

    @Test
    void jdkListenerAssemblesFragmentsAndReportsCloseOnce() {
        List<String> texts = new ArrayList<>();
        List<Integer> closes = new ArrayList<>();
        Gateway.JdkListener listener = new Gateway.JdkListener(new Gateway.Events() {
            @Override
            public void text(String message) {
                texts.add(message);
            }

            @Override
            public void closed(int code, String reason) {
                closes.add(code);
            }

            @Override
            public void failed(Throwable error) {
                closes.add(-1);
            }
        });
        StubWebSocket ws = new StubWebSocket();
        listener.onOpen(ws);
        listener.onText(ws, "{\"op\":", false);
        listener.onText(ws, "11}", true);
        listener.onText(ws, "{}", true);
        listener.onClose(ws, 4000, "x");
        listener.onError(ws, new RuntimeException());
        assertEquals(List.of("{\"op\":11}", "{}"), texts);
        assertEquals(List.of(4000), closes);
        assertEquals(4, ws.requested);
    }

    private FakeSocket open() {
        gateway.start();
        scheduler.runDue();
        assertEquals(Gateway.DEFAULT_URI, connector.uris.get(0));
        return connector.sockets.get(0);
    }

    private void hello(FakeSocket socket, long interval) {
        socket.receive("{\"op\":10,\"d\":{\"heartbeat_interval\":" + interval + "}}");
        scheduler.runDue();
    }

    private FakeSocket readySession() {
        FakeSocket socket = open();
        hello(socket, 40_000);
        socket.receive("{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"session-1\","
                + "\"resume_gateway_url\":\"wss://resume.discord.gg/\"}}");
        scheduler.runDue();
        return socket;
    }

    private static final class FakeScheduler implements Gateway.Scheduler {
        private record Task(long at, long order, Runnable runnable, boolean[] cancelled) { }

        private final PriorityQueue<Task> queue = new PriorityQueue<>(
                Comparator.comparingLong(Task::at).thenComparingLong(Task::order));
        private long now = 1_000_000;
        private long order;
        boolean shutdown;

        @Override
        public Runnable schedule(Runnable task, long delayMs) {
            boolean[] cancelled = {false};
            if (!shutdown) queue.add(new Task(now + delayMs, order++, task, cancelled));
            return () -> cancelled[0] = true;
        }

        @Override
        public void execute(Runnable task) {
            schedule(task, 0);
        }

        @Override
        public long now() {
            return now;
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        void runDue() {
            advance(0);
        }

        void advance(long ms) {
            long target = now + ms;
            while (!queue.isEmpty() && queue.peek().at() <= target) {
                Task task = queue.poll();
                now = Math.max(now, task.at());
                if (!task.cancelled()[0]) task.runnable().run();
            }
            now = target;
        }
    }

    private static final class FakeLimits implements Gateway.SessionLimits {
        int calls;
        int remaining = 1000;
        long resetAfter;
        String url = "wss://gateway.discord.gg";
        Throwable error;
        JsonElement raw;

        @Override
        public CompletableFuture<JsonElement> gatewayBot() {
            calls++;
            if (error != null) return CompletableFuture.failedFuture(error);
            if (raw != null) return CompletableFuture.completedFuture(raw);
            JsonObject limit = new JsonObject();
            limit.addProperty("total", 1000);
            limit.addProperty("remaining", remaining);
            limit.addProperty("reset_after", resetAfter);
            limit.addProperty("max_concurrency", 1);
            JsonObject body = new JsonObject();
            body.addProperty("url", url);
            body.addProperty("shards", 1);
            body.add("session_start_limit", limit);
            return CompletableFuture.completedFuture(body);
        }
    }

    private static final class FakeConnector implements Gateway.Connector {
        final List<URI> uris = new ArrayList<>();
        final List<FakeSocket> sockets = new ArrayList<>();
        boolean fail;

        @Override
        public CompletableFuture<Gateway.Socket> connect(URI uri, Gateway.Events events) {
            uris.add(uri);
            if (fail) return CompletableFuture.failedFuture(new java.io.IOException("refused"));
            FakeSocket socket = new FakeSocket(events);
            sockets.add(socket);
            return CompletableFuture.completedFuture(socket);
        }
    }

    private static final class FakeSocket implements Gateway.Socket {
        final Gateway.Events events;
        final List<JsonObject> sent = new ArrayList<>();
        Integer closeCode;

        FakeSocket(Gateway.Events events) {
            this.events = events;
        }

        @Override
        public void send(String text) {
            assertNull(closeCode, "send after close");
            sent.add(JsonParser.parseString(text).getAsJsonObject());
        }

        @Override
        public void close(int code, String reason) {
            closeCode = code;
        }

        void receive(String text) {
            events.text(text);
        }

        JsonObject last() {
            return sent.get(sent.size() - 1);
        }
    }

    private static final class StubWebSocket implements WebSocket {
        int requested;

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void request(long n) {
            requested += (int) n;
        }

        @Override
        public String getSubprotocol() {
            return "";
        }

        @Override
        public boolean isOutputClosed() {
            return false;
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }

        @Override
        public void abort() {
        }
    }
}
