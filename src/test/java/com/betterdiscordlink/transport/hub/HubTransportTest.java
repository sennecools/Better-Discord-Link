package com.betterdiscordlink.transport.hub;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HubTransportTest {
    private static final HubTransport.Timing FAST = new HubTransport.Timing(Duration.ofMillis(150),
            Duration.ofMillis(450), Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofMillis(20),
            Duration.ofMillis(300), Duration.ofSeconds(2));

    private FakeHub hub;
    private TestHost host;
    private HubTransport transport;

    @BeforeEach
    void setUp() throws Exception {
        hub = new FakeHub();
        host = new TestHost(hub.uri());
        transport = new HubTransport(host, FAST, System::currentTimeMillis);
    }

    @AfterEach
    void tearDown() throws Exception {
        transport.close();
        hub.close();
    }

    private FakeHub.Peer welcomed(String session) throws Exception {
        FakeHub.Peer peer = hub.accept();
        JsonObject hello = peer.next();
        assertEquals("hello", hello.get("type").getAsString());
        peer.welcome(session);
        assertEquals("welcome", host.next().type());
        return peer;
    }

    private FakeHub.Peer websiteWelcomed(String session) throws Exception {
        return websiteWelcomed(session, null);
    }

    private FakeHub.Peer websiteWelcomed(String session, JsonElement contextFlag) throws Exception {
        FakeHub.Peer peer = hub.accept();
        assertEquals("hello", peer.next().get("type").getAsString());
        JsonObject data = new JsonObject();
        data.addProperty("protocolVersion", 1);
        data.addProperty("session", session);
        data.addProperty("websiteChat", true);
        if (contextFlag != null) {
            data.add("websiteChatContext", contextFlag);
        }
        peer.send("welcome", session, data);
        assertEquals("welcome", host.next().type());
        return peer;
    }

    private static JsonObject nextApp(FakeHub.Peer peer) throws InterruptedException {
        while (true) {
            JsonObject frame = peer.next();
            if (!frame.get("type").getAsString().equals("ping")) {
                return frame;
            }
        }
    }

    private static JsonObject chat(String text) {
        JsonObject data = new JsonObject();
        data.addProperty("text", text);
        return data;
    }

    private static JsonObject event(String event) {
        JsonObject data = new JsonObject();
        data.addProperty("event", event);
        data.addProperty("bootId", "boot");
        data.addProperty("text", event);
        return data;
    }

    private static void ack(FakeHub.Peer peer, String session, JsonObject frame) throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("refId", frame.get("id").getAsString());
        data.addProperty("ok", true);
        data.add("error", JsonNull.INSTANCE);
        peer.send("ack", session, data);
    }

    @Test
    void sendsAuthorizedHelloAndAcceptsWelcome() throws Exception {
        transport.start();
        FakeHub.Peer peer = hub.accept();
        assertEquals("Bearer secret-token", peer.headers.get("authorization"));

        JsonObject hello = peer.next();
        assertEquals(1, hello.get("v").getAsInt());
        assertEquals("hello", hello.get("type").getAsString());
        assertEquals("", hello.get("session").getAsString());
        assertEquals(1, hello.get("seq").getAsLong());
        assertEquals("atm10", hello.get("origin").getAsString());
        assertEquals(1, hello.getAsJsonObject("data").get("protocolVersion").getAsInt());
        assertFalse(transport.connected());

        peer.welcome("s1");
        Received welcome = host.next();
        assertEquals("welcome", welcome.type());
        assertEquals("s1", welcome.data().get("session").getAsString());
        assertTrue(transport.connected());

        assertTrue(transport.send("chat.minecraft", chat("hi")));
        JsonObject chat = nextApp(peer);
        assertEquals("s1", chat.get("session").getAsString());
        assertTrue(chat.get("seq").getAsLong() > 1);
    }

    @Test
    void oldHubLeavesWebsiteChatInGameAndContinuesNormalChat() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("old");
        assertEquals("game_only", transport.sendWebsite(UUID.randomUUID(), "Visitor", "hello").getNow(null));
        assertTrue(transport.send("chat.minecraft", chat("normal")));
        JsonObject frame = nextApp(peer);
        assertEquals("chat.minecraft", frame.get("type").getAsString());
        ack(peer, "old", frame);
    }

    @Test
    void welcomeCannotEnableWebsiteChatWithoutAnAdvertisement() throws Exception {
        host.advertiseWebsiteChat = false;
        transport.start();
        FakeHub.Peer peer = websiteWelcomed("unsolicited");
        assertEquals("game_only", transport.sendWebsite(UUID.randomUUID(), "Visitor", "hello").getNow(null));
        assertEquals("ping", peer.next().get("type").getAsString());
    }

    @Test
    void websiteChatSharesOnePostAndWaitsForItsApplicationResult() throws Exception {
        transport.start();
        FakeHub.Peer peer = websiteWelcomed("s1");
        UUID id = UUID.randomUUID();
        JsonObject context = new JsonObject();
        context.addProperty("rank", "Builder");
        CompletableFuture<String> result = transport.sendWebsite(id, "Visitor", "hello", context);
        assertSame(result, transport.sendWebsite(id, "Another name", "another text"));
        JsonObject frame = nextApp(peer);
        assertEquals("chat.website", frame.get("type").getAsString());
        assertEquals("atm10", frame.get("origin").getAsString());
        assertEquals("s1", frame.get("session").getAsString());
        JsonObject payload = frame.getAsJsonObject("data");
        assertEquals(Set.of("messageId", "name", "text"), payload.keySet());
        assertEquals(id.toString(), payload.get("messageId").getAsString());
        assertEquals("Visitor", payload.get("name").getAsString());
        assertEquals("hello", payload.get("text").getAsString());
        ack(peer, "s1", frame);

        JsonObject status = new JsonObject();
        status.addProperty("messageId", id.toString());
        status.addProperty("status", "sent");
        String stale = peer.send("chat.website.result", "stale", status);
        JsonObject error = nextApp(peer);
        assertEquals("error", error.get("type").getAsString());
        assertEquals(stale, error.getAsJsonObject("data").get("refId").getAsString());
        assertFalse(result.isDone());

        String ref = peer.send("chat.website.result", "s1", status);
        assertEquals("sent", result.get(2, TimeUnit.SECONDS));
        JsonObject response = nextApp(peer);
        assertEquals("ack", response.get("type").getAsString());
        assertEquals(ref, response.getAsJsonObject("data").get("refId").getAsString());
        assertSame(result, transport.sendWebsite(id, "Visitor", "hello"));
        assertEquals("ping", peer.next().get("type").getAsString());
    }

    @Test
    void negotiatedWebsiteContextFollowsOnlyItsOwnSend() throws Exception {
        transport.start();
        FakeHub.Peer peer = websiteWelcomed("s1", new JsonPrimitive(true));
        UUID id = UUID.randomUUID();
        JsonObject context = new JsonObject();
        context.addProperty("rank", "Builder");
        JsonObject reply = new JsonObject();
        reply.addProperty("name", "Ally");
        reply.addProperty("text", "Hello");
        reply.addProperty("discordMessageId", "1234567890123456789");
        context.add("reply", reply);
        CompletableFuture<String> result = transport.sendWebsite(id, "Visitor", "replying", context);
        assertSame(result, transport.sendWebsite(id, "Visitor", "duplicate"));
        assertTrue(transport.send("chat.minecraft", chat("normal")));
        transport.sendWebsite(UUID.randomUUID(), "Visitor", "plain website message");

        JsonObject quoted = nextApp(peer);
        assertEquals("chat.website", quoted.get("type").getAsString());
        assertEquals(context, quoted.getAsJsonObject("data").getAsJsonObject("context"));
        ack(peer, "s1", quoted);
        JsonObject normal = nextApp(peer);
        assertEquals("chat.minecraft", normal.get("type").getAsString());
        assertFalse(normal.getAsJsonObject("data").has("context"));
        ack(peer, "s1", normal);
        JsonObject plain = nextApp(peer);
        assertEquals("chat.website", plain.get("type").getAsString());
        assertEquals("plain website message", plain.getAsJsonObject("data").get("text").getAsString());
        assertFalse(plain.getAsJsonObject("data").has("context"));
        ack(peer, "s1", plain);
    }

    @Test
    void contextFlagMustBeBooleanTrue() throws Exception {
        transport.start();
        FakeHub.Peer peer = websiteWelcomed("s1", new JsonPrimitive("true"));
        JsonObject context = new JsonObject();
        context.addProperty("rank", "Builder");
        transport.sendWebsite(UUID.randomUUID(), "Visitor", "hello", context);
        JsonObject frame = nextApp(peer);
        assertEquals("chat.website", frame.get("type").getAsString());
        assertFalse(frame.getAsJsonObject("data").has("context"));
        ack(peer, "s1", frame);
    }

    @Test
    void inFlightWebsiteChatDisconnectsWithoutReplay() throws Exception {
        transport.start();
        FakeHub.Peer first = websiteWelcomed("s1");
        UUID id = UUID.randomUUID();
        CompletableFuture<String> result = transport.sendWebsite(id, "Visitor", "hello");
        assertEquals("chat.website", nextApp(first).get("type").getAsString());
        first.drop();
        assertEquals("ambiguous", result.get(2, TimeUnit.SECONDS));

        FakeHub.Peer second = websiteWelcomed("s2");
        assertSame(result, transport.sendWebsite(id, "Visitor", "hello"));
        assertEquals("ping", second.next().get("type").getAsString());
    }

    @Test
    void unansweredWebsiteChatTimesOutEvenAfterHubAcknowledgesIt() throws Exception {
        transport = new HubTransport(host, new HubTransport.Timing(FAST.ping(), Duration.ofSeconds(30), FAST.welcome(),
                FAST.send(), FAST.backoffBase(), FAST.backoffMax(), FAST.drain()), System::currentTimeMillis);
        transport.start();
        FakeHub.Peer peer = websiteWelcomed("s1");
        UUID id = UUID.randomUUID();
        CompletableFuture<String> result = transport.sendWebsite(id, "Visitor", "hello");
        JsonObject frame = nextApp(peer);
        assertEquals("chat.website", frame.get("type").getAsString());
        ack(peer, "s1", frame);

        assertEquals("ambiguous", result.get(7, TimeUnit.SECONDS));
        assertTrue(transport.connected());
        assertSame(result, transport.sendWebsite(id, "Visitor", "hello"));
        JsonObject late = new JsonObject();
        late.addProperty("messageId", id.toString());
        late.addProperty("status", "sent");
        String ref = peer.send("chat.website.result", "s1", late);
        JsonObject response = nextApp(peer);
        assertEquals("ack", response.get("type").getAsString());
        assertEquals(ref, response.getAsJsonObject("data").get("refId").getAsString());
        assertEquals("ambiguous", result.getNow(null));
    }

    @Test
    void forwardsAcksAndDeduplicatesInboundMessages() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        JsonObject message = FakeHub.Peer.envelope("chat.discord", "evt-1", "s1", peer.nextSeq(), chat("hello"));
        peer.sendRaw(message.toString());
        peer.sendRaw(FakeHub.Peer.envelope("chat.discord", "evt-1", "s1", peer.nextSeq(), chat("hello")).toString());

        Received received = host.next();
        assertEquals("chat.discord", received.type());
        assertEquals("hello", received.data().get("text").getAsString());
        for (int i = 0; i < 2; i++) {
            JsonObject ack = peer.next("ack");
            assertEquals("evt-1", ack.getAsJsonObject("data").get("refId").getAsString());
            assertTrue(ack.getAsJsonObject("data").get("ok").getAsBoolean());
        }
        assertNull(host.poll(200));
    }

    @Test
    void forwardsAcksAndDeduplicatesChatUpdates() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        for (String type : List.of("chat.edit", "chat.reactions", "chat.linked")) {
            String id = "evt-" + type;
            peer.sendRaw(FakeHub.Peer.envelope(type, id, "s1", peer.nextSeq(), chat(type)).toString());
            peer.sendRaw(FakeHub.Peer.envelope(type, id, "s1", peer.nextSeq(), chat(type)).toString());

            Received received = host.next();
            assertEquals(type, received.type());
            assertEquals(chat(type), received.data());
            for (int i = 0; i < 2; i++) {
                JsonObject ack = peer.next("ack").getAsJsonObject("data");
                assertEquals(id, ack.get("refId").getAsString());
                assertTrue(ack.get("ok").getAsBoolean());
            }
            assertNull(host.poll(200));
        }
    }

    @Test
    void forwardsServerCommandWithItsEnvelopeIdAndSendsResult() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        JsonObject command = new JsonObject();
        command.addProperty("command", "list");
        command.addProperty("actor", "senne1009");
        command.addProperty("refId", "spoofed");
        peer.sendRaw(FakeHub.Peer.envelope("server.command", "cmd-1", "s1", peer.nextSeq(), command).toString());

        Received received = host.next();
        assertEquals("server.command", received.type());
        assertEquals("list", received.data().get("command").getAsString());
        assertEquals("cmd-1", received.data().get("refId").getAsString());
        assertEquals("cmd-1", peer.next("ack").getAsJsonObject("data").get("refId").getAsString());

        JsonObject result = new JsonObject();
        result.addProperty("refId", "cmd-1");
        result.addProperty("ok", true);
        result.addProperty("output", "There are 0 of a max of 20 players online:");
        result.add("error", JsonNull.INSTANCE);
        assertTrue(transport.send("server.command.result", result));
        JsonObject frame = nextApp(peer);
        assertEquals("server.command.result", frame.get("type").getAsString());
        assertEquals("cmd-1", frame.getAsJsonObject("data").get("refId").getAsString());
    }

    @Test
    void bridgeFailureIsNackedAndCanBeRedelivered() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        host.failNext = new IllegalStateException("boom");
        peer.sendRaw(FakeHub.Peer.envelope("chat.remote", "evt-2", "s1", peer.nextSeq(), chat("x")).toString());
        JsonObject nack = peer.next("ack").getAsJsonObject("data");
        assertFalse(nack.get("ok").getAsBoolean());
        assertEquals("INTERNAL", nack.get("error").getAsString());

        peer.sendRaw(FakeHub.Peer.envelope("chat.remote", "evt-2", "s1", peer.nextSeq(), chat("x")).toString());
        assertEquals("chat.remote", host.next().type());
        assertTrue(peer.next("ack").getAsJsonObject("data").get("ok").getAsBoolean());
    }

    @Test
    void rejectsInvalidEnvelopesWithErrors() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");

        JsonObject v2 = FakeHub.Peer.envelope("chat.discord", "bad-v", "s1", peer.nextSeq(), chat("x"));
        v2.addProperty("v", 2);
        assertError(peer, v2.toString(), "UNSUPPORTED_VERSION", "bad-v");

        JsonObject origin = FakeHub.Peer.envelope("chat.discord", "bad-origin", "s1", peer.nextSeq(), chat("x"));
        origin.addProperty("origin", "atm10");
        assertError(peer, origin.toString(), "INVALID_ENVELOPE", "bad-origin");

        assertError(peer, FakeHub.Peer.envelope("chat.discord", "stale", "old", peer.nextSeq(), chat("x")).toString(),
                "STALE_SESSION", "stale");
        assertError(peer, FakeHub.Peer.envelope("chat.discord", "replay", "s1", 1, chat("x")).toString(),
                "INVALID_SEQ", "replay");
        assertError(peer, FakeHub.Peer.envelope("bogus.type", "unknown", "s1", peer.nextSeq(), chat("x")).toString(),
                "UNSUPPORTED_TYPE", "unknown");
        assertError(peer, "{nope", "INVALID_ENVELOPE", null);
        assertError(peer, FakeHub.Peer.envelope("chat.discord", "huge", "s1", peer.nextSeq(),
                chat("x".repeat(Envelope.MAX_FRAME_BYTES))).toString(), "FRAME_TOO_LARGE", null);

        assertNull(host.poll(200));
        assertTrue(transport.connected());
    }

    private static void assertError(FakeHub.Peer peer, String frame, String code, String refId) throws Exception {
        peer.sendRaw(frame);
        JsonObject error = peer.next("error").getAsJsonObject("data");
        assertEquals(code, error.get("code").getAsString());
        if (refId == null) {
            assertTrue(error.get("refId").isJsonNull());
        } else {
            assertEquals(refId, error.get("refId").getAsString());
        }
    }

    @Test
    void framesBeforeWelcomeAreRejected() throws Exception {
        transport.start();
        FakeHub.Peer peer = hub.accept();
        peer.next();
        peer.sendRaw(FakeHub.Peer.envelope("chat.discord", "early", "", peer.nextSeq(), chat("x")).toString());
        JsonObject error = peer.next("error").getAsJsonObject("data");
        assertEquals("INVALID_STATE", error.get("code").getAsString());
        assertNull(host.poll(100));
    }

    @Test
    void incompatibleWelcomeClosesWithUnsupportedVersion() throws Exception {
        transport.start();
        FakeHub.Peer peer = hub.accept();
        peer.next();
        JsonObject data = new JsonObject();
        data.addProperty("protocolVersion", 2);
        data.addProperty("session", "s1");
        peer.send("welcome", "s1", data);
        assertTrue(peer.awaitClosed(3000));
        assertEquals(HubTransport.CLOSE_UNSUPPORTED_VERSION, peer.closeCode);
        assertFalse(transport.connected());
        assertNull(host.poll(100));
    }

    @Test
    void welcomeWithoutSessionDropsTheConnection() throws Exception {
        transport.start();
        FakeHub.Peer peer = hub.accept();
        peer.next();
        JsonObject data = new JsonObject();
        data.addProperty("protocolVersion", 1);
        peer.send("welcome", "", data);
        assertTrue(peer.awaitClosed(3000));
        assertFalse(transport.connected());
        assertNotNull(hub.accept(), "client reconnects");
    }

    @Test
    void answersHubPingWithPong() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        JsonObject ping = new JsonObject();
        ping.addProperty("ts", 1234L);
        peer.send("ping", "s1", ping);
        assertEquals(1234L, peer.next("pong").getAsJsonObject("data").get("ts").getAsLong());
    }

    @Test
    void heartbeatKeepsLiveSessionAndDropsSilentOne() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        for (int i = 0; i < 6; i++) {
            JsonObject ping = peer.next("ping");
            JsonObject pong = new JsonObject();
            pong.add("ts", ping.getAsJsonObject("data").get("ts"));
            peer.send("pong", "s1", pong);
        }
        assertTrue(transport.connected());
        assertNull(hub.acceptNone(0));

        assertTrue(peer.awaitClosed(3000), "silent hub must be dropped");
        assertTrue(host.disconnects.tryAcquire(3, TimeUnit.SECONDS));
        assertNotNull(hub.accept(), "client reconnects");
    }

    @Test
    void missingWelcomeTimesOutAndReconnects() throws Exception {
        transport.start();
        FakeHub.Peer peer = hub.accept();
        peer.next();
        assertTrue(peer.awaitClosed(3000));
        assertNotNull(hub.accept());
        assertFalse(host.disconnects.tryAcquire(100, TimeUnit.MILLISECONDS), "never welcomed, nothing to report");
    }

    @Test
    void supersededSessionReportsDisconnectAndReconnects() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        peer.close(HubTransport.CLOSE_SUPERSEDED);
        assertTrue(host.disconnects.tryAcquire(3, TimeUnit.SECONDS));
        assertFalse(transport.connected());
        FakeHub.Peer next = welcomed("s2");
        assertTrue(transport.connected());
        assertNotNull(next);
    }

    @Test
    void rejectedTokenKeepsRetryingWithBackoff() throws Exception {
        hub.rejectStatus = 401;
        transport.start();
        assertNull(hub.acceptNone(700));
        assertTrue(hub.attempts() >= 2, "attempts: " + hub.attempts());
        assertFalse(transport.connected());
        hub.rejectStatus = 0;
        welcomed("s1");
        assertTrue(transport.connected());
    }

    @Test
    void queuesWhileOfflineAndFlushesByPriority() throws Exception {
        JsonObject bind = new JsonObject();
        bind.addProperty("challengeId", "c");
        bind.addProperty("expiresAt", System.currentTimeMillis() + 60_000);
        assertTrue(transport.send("console.batch", new JsonObject()));
        assertTrue(transport.send("chat.minecraft", chat("queued")));
        assertTrue(transport.send("challenge.bind", bind));
        assertTrue(transport.send("server.event", event("starting")));
        assertFalse(transport.send("state.resync", new JsonObject()), "session-scoped needs a session");
        assertFalse(transport.send("challenge.reserve", new JsonObject()), "session-scoped needs a session");

        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        List<String> order = new ArrayList<>();
        long lastSeq = 1;
        for (int i = 0; i < 4; i++) {
            JsonObject frame = nextApp(peer);
            order.add(frame.get("type").getAsString());
            assertEquals("s1", frame.get("session").getAsString());
            assertTrue(frame.get("seq").getAsLong() > lastSeq);
            lastSeq = frame.get("seq").getAsLong();
        }
        assertEquals(List.of("challenge.bind", "server.event", "chat.minecraft", "console.batch"), order);
        assertTrue(transport.send("state.resync", new JsonObject()));
    }

    @Test
    void unackedFramesAreResentWithSameIdAfterReconnect() throws Exception {
        transport.start();
        FakeHub.Peer first = welcomed("s1");
        assertTrue(transport.send("sync.result", new JsonObject()));
        JsonObject sync = nextApp(first);
        assertTrue(transport.send("chat.minecraft", chat("one")));
        JsonObject chat = nextApp(first);
        assertEquals("sync.result", sync.get("type").getAsString());
        ack(first, "s1", sync);
        first.next("ping");
        first.drop();

        FakeHub.Peer second = welcomed("s2");
        JsonObject resent = nextApp(second);
        assertEquals(chat.get("id").getAsString(), resent.get("id").getAsString());
        assertEquals("s2", resent.get("session").getAsString());
        ack(second, "s2", resent);
        second.next("ping");
        second.drop();

        FakeHub.Peer third = welcomed("s3");
        JsonObject frame = third.next();
        assertEquals("ping", frame.get("type").getAsString(), "nothing left to resend");
    }

    @Test
    void closeDrainsLifecycleEventsBeforeClosing() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        Thread acker = new Thread(() -> {
            try {
                JsonObject frame = nextApp(peer);
                ack(peer, "s1", frame);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        acker.start();
        assertTrue(transport.send("server.event", event("stopped")));
        transport.close();
        acker.join(3000);

        assertTrue(peer.awaitClosed(3000));
        assertEquals(HubTransport.CLOSE_NORMAL, peer.closeCode);
        assertFalse(host.disconnects.tryAcquire(100, TimeUnit.MILLISECONDS));
        assertNull(hub.acceptNone(500), "no reconnect after close");
        assertFalse(transport.send("chat.minecraft", chat("late")));
    }

    @Test
    void closeDrainIsBounded() throws Exception {
        transport.start();
        FakeHub.Peer peer = welcomed("s1");
        assertTrue(transport.send("server.event", event("stopped")));
        long started = System.nanoTime();
        transport.close();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals("server.event", nextApp(peer).get("type").getAsString());
        assertTrue(elapsed < FAST.drain().toMillis() + 1500, "close took " + elapsed + " ms");
    }

    @Test
    void closeWhileOfflineDoesNotWait() {
        transport.send("server.event", event("stopped"));
        long started = System.nanoTime();
        transport.close();
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 500);
    }

    @Test
    void rejectsUnsupportedAndOversizedOutboundFrames() {
        assertFalse(transport.send("chat.discord", new JsonObject()));
        assertFalse(transport.send("hello", new JsonObject()));
        JsonObject lines = new JsonObject();
        JsonArray array = new JsonArray();
        array.add("x".repeat(Envelope.MAX_FRAME_BYTES));
        lines.add("lines", array);
        assertFalse(transport.send("console.batch", lines));
    }

    @Test
    void bridgeHelloMatchesTheContractFixture(@TempDir Path directory) throws Exception {
        Config config = new Config();
        config.mode = Config.MODE_HUB;
        config.hubUrl = "ws://127.0.0.1:" + hub.uri().getPort();
        config.hubToken = "bridge-token";
        config.serverId = "atm10";
        config.console = true;
        Bridge bridge = new Bridge(directory, config, "1.21.1", "neoforge", (type, data) -> { });
        try (HubTransport real = new HubTransport(bridge)) {
            real.start();
            FakeHub.Peer peer = hub.accept();
            assertEquals("Bearer bridge-token", peer.headers.get("authorization"));
            JsonObject hello = peer.next();
            JsonObject data = hello.getAsJsonObject("data");
            JsonObject fixture;
            try (InputStream in = getClass().getResourceAsStream("/contracts/v1/hello.json")) {
                fixture = Envelope.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).data();
            }
            assertEquals(new TreeSet<>(fixture.keySet()), new TreeSet<>(data.keySet()));
            assertEquals("atm10", hello.get("origin").getAsString());
            assertEquals(HubTransport.MOD_VERSION, data.get("modVersion").getAsString());
            assertEquals("1.21.1", data.get("mcVersion").getAsString());
            assertEquals("neoforge", data.get("loader").getAsString());
            assertEquals(bridge.bootId(), data.get("bootId").getAsString());
            assertEquals(0, data.get("lastRevision").getAsLong());
            Set<String> capabilities = new TreeSet<>();
            data.getAsJsonArray("capabilities").forEach(e -> capabilities.add(e.getAsString()));
            assertEquals(Set.of("chat", "chat.updates", "global_chat", "verify", "console", "events", "player_profiles", "website_chat"),
                    capabilities);
        } finally {
            bridge.close();
        }
    }

    @Test
    void startTwiceIsAnError() {
        transport.start();
        assertThrows(IllegalStateException.class, transport::start);
    }

    @Test
    void resolvesEndpointFromHubUrl() {
        assertEquals(URI.create("wss://hub.example/mc-link/ws"), HubTransport.endpoint("wss://hub.example"));
        assertEquals(URI.create("wss://hub.example/mc-link/ws"), HubTransport.endpoint("wss://hub.example/"));
        assertEquals(URI.create("ws://10.0.0.2:8080/bot/mc-link/ws"), HubTransport.endpoint("ws://10.0.0.2:8080/bot/"));
        assertEquals(URI.create("wss://hub.example/mc-link/ws"), HubTransport.endpoint("wss://hub.example/mc-link/ws"));
        assertThrows(IllegalArgumentException.class, () -> HubTransport.endpoint("https://hub.example"));
        assertThrows(IllegalArgumentException.class, () -> HubTransport.endpoint("not a url"));
    }

    @Test
    void backoffGrowsExponentiallyWithJitterAndCaps() {
        HubTransport.Timing timing = HubTransport.Timing.DEFAULT;
        for (int i = 0; i < 50; i++) {
            long first = HubTransport.backoffMillis(1, timing);
            long third = HubTransport.backoffMillis(3, timing);
            long late = HubTransport.backoffMillis(30, timing);
            assertTrue(first >= 800 && first <= 1200, "first " + first);
            assertTrue(third >= 3200 && third <= 4800, "third " + third);
            assertTrue(late >= 48_000 && late <= 60_000, "late " + late);
        }
    }

    record Received(String type, JsonObject data) {
    }

    static final class TestHost implements HubTransport.Host {
        private final URI uri;
        private final BlockingQueue<Received> received = new LinkedBlockingQueue<>();
        final Semaphore disconnects = new Semaphore(0);
        volatile RuntimeException failNext;
        boolean advertiseWebsiteChat = true;

        TestHost(URI uri) {
            this.uri = uri;
        }

        Received next() throws InterruptedException {
            Received next = received.poll(10, TimeUnit.SECONDS);
            assertNotNull(next, "bridge received nothing");
            return next;
        }

        Received poll(long millis) throws InterruptedException {
            return received.poll(millis, TimeUnit.MILLISECONDS);
        }

        @Override
        public URI endpoint() {
            return uri;
        }

        @Override
        public String token() {
            return "secret-token";
        }

        @Override
        public String serverId() {
            return "atm10";
        }

        @Override
        public JsonObject hello() {
            JsonObject data = new JsonObject();
            data.addProperty("protocolVersion", 1);
            data.addProperty("lastRevision", 0);
            if (advertiseWebsiteChat) {
                JsonArray capabilities = new JsonArray();
                capabilities.add("website_chat");
                data.add("capabilities", capabilities);
            }
            return data;
        }

        @Override
        public void receive(String type, JsonObject data) {
            RuntimeException failure = failNext;
            if (failure != null) {
                failNext = null;
                throw failure;
            }
            received.add(new Received(type, data));
        }

        @Override
        public void disconnected() {
            disconnects.release();
        }
    }
}
