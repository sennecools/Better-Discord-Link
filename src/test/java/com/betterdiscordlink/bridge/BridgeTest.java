package com.betterdiscordlink.bridge;

import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.AdmissionPolicy;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String STEVE_DISCORD = "123456789012345678";
    private static final String ALEX_DISCORD = "223456789012345678";

    @TempDir
    Path dir;

    private final List<String> events = new ArrayList<>();
    private final List<Bridge> bridges = new ArrayList<>();
    private FakeTransport transport;

    @AfterEach
    void closeAll() {
        bridges.forEach(Bridge::close);
    }

    @Test
    void welcomeOnEmptyCacheRequestsFullResyncAndReservesChallenges() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("atm10", 3));
        assertEquals(0, transport.last("state.resync").get("fromRevision").getAsLong());
        assertEquals(8, transport.last("challenge.reserve").get("count").getAsInt());
        assertTrue(bridge.connected());
    }

    @Test
    void chunkedSnapshotIsAppliedPersistedAndAnnouncedOnce() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("atm10", 3));
        bridge.receive("state.snapshot", chunk("snap", 3, 0, 2, link(STEVE, STEVE_DISCORD)));
        assertEquals(-1, bridge.revision());
        bridge.receive("state.snapshot", chunk("snap", 3, 1, 2, link(ALEX, ALEX_DISCORD)));
        assertEquals(3, bridge.revision());
        assertEquals(2, bridge.snapshot().links().size());
        assertEquals(List.of(Bridge.IDENTITY_CHANGED), events);
        bridge.close();

        Bridge reloaded = started(hubConfig());
        assertEquals(3, reloaded.revision());
        assertEquals(STEVE_DISCORD, reloaded.snapshot().links().get(STEVE).discordId());
    }

    @Test
    void deltasApplyInOrderIgnoreDuplicatesAndResyncOnGap() throws IOException {
        Bridge bridge = synced(hubConfig(), 3);
        bridge.receive("state.delta", upsert(4, 3, ALEX, ALEX_DISCORD));
        assertEquals(4, bridge.revision());
        bridge.receive("state.delta", upsert(4, 3, ALEX, ALEX_DISCORD));
        assertEquals(4, bridge.revision());
        transport.sent.clear();
        bridge.receive("state.delta", removal(7, 6, ALEX_DISCORD));
        assertEquals(4, bridge.revision());
        assertEquals(4, transport.last("state.resync").get("fromRevision").getAsLong());
        bridge.receive("state.delta", removal(5, 4, ALEX_DISCORD));
        assertEquals(5, bridge.revision());
        assertFalse(bridge.snapshot().links().containsKey(ALEX));
    }

    @Test
    void repeatedGapWithoutProgressEscalatesToFullResync() throws IOException {
        Bridge bridge = synced(hubConfig(), 3);
        bridge.receive("state.delta", removal(9, 8, ALEX_DISCORD));
        assertEquals(3, transport.last("state.resync").get("fromRevision").getAsLong());
        bridge.tick(System.currentTimeMillis() + Bridge.RESYNC_RETRY_MS + 1);
        assertEquals(0, transport.last("state.resync").get("fromRevision").getAsLong());
    }

    @Test
    void deltasDuringFullResyncAreBufferedAndReplayed() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("atm10", 3));
        bridge.receive("state.delta", upsert(4, 3, ALEX, ALEX_DISCORD));
        bridge.receive("state.delta", upsert(3, 2, STEVE, STEVE_DISCORD));
        assertEquals(-1, bridge.revision());
        bridge.receive("state.snapshot", chunk("s", 3, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertEquals(4, bridge.revision());
        assertEquals(2, bridge.snapshot().links().size());
        assertEquals(List.of(Bridge.IDENTITY_CHANGED), events);
    }

    @Test
    void hubResetToLowerRevisionTriggersAcceptedFullResync() throws IOException {
        Bridge bridge = synced(hubConfig(), 10);
        bridge.receive("state.snapshot", chunk("stale", 2, 0, 1));
        assertEquals(10, bridge.revision());
        bridge.receive("welcome", welcome("atm10", 2));
        assertEquals(0, transport.last("state.resync").get("fromRevision").getAsLong());
        bridge.receive("state.snapshot", chunk("reset", 2, 0, 1));
        assertEquals(2, bridge.revision());
    }

    @Test
    void upToDateWelcomeSendsNoResync() throws IOException {
        synced(hubConfig(), 5);
        transport.sent.clear();
        transport.bridge.receive("welcome", welcome("atm10", 5));
        assertNull(transport.last("state.resync"));
    }

    @Test
    void mismatchedHubServerIdIsIgnored() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("other", 3));
        bridge.receive("state.snapshot", chunk("s", 3, 0, 1, link(STEVE, STEVE_DISCORD)));
        bridge.receive("chat.discord", new JsonObject());
        assertEquals(-1, bridge.revision());
        assertTrue(events.isEmpty());
        assertNull(transport.last("state.resync"));
    }

    @Test
    void messagesBeforeWelcomeOrAfterDisconnectAreIgnored() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("state.snapshot", chunk("s", 3, 0, 1));
        assertEquals(-1, bridge.revision());
        bridge.receive("welcome", welcome("atm10", 3));
        bridge.receive("state.snapshot", chunk("s", 3, 0, 2));
        bridge.disconnected();
        bridge.receive("state.snapshot", chunk("s", 3, 1, 2));
        assertEquals(-1, bridge.revision());
    }

    @Test
    void invalidChunkRequestsFreshSnapshotAndTimeoutRetries() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("atm10", 3));
        bridge.receive("state.snapshot", chunk("s", 3, 0, 2));
        transport.sent.clear();
        bridge.tick(System.currentTimeMillis() + Bridge.ASSEMBLY_TIMEOUT_MS + 1);
        assertEquals(0, transport.last("state.resync").get("fromRevision").getAsLong());
        bridge.receive("state.snapshot", chunk("t", 3, 1, 2));
        bridge.receive("state.snapshot", chunk("t", 4, 0, 2));
        assertEquals(-1, bridge.revision());
    }

    @Test
    void reentrantTransportCanAnswerInlineAndEventsFireOutsideTheLock() throws IOException {
        transport = new FakeTransport();
        transport.responder = (type, data) -> {
            if ("state.resync".equals(type)) {
                transport.bridge.receive("state.snapshot", chunk("inline", 1, 0, 1, link(STEVE, STEVE_DISCORD)));
            } else if ("challenge.reserve".equals(type)) {
                transport.bridge.receive("challenge.reserved", reserved(data.get("count").getAsInt()));
            }
        };
        List<Boolean> lockFree = new ArrayList<>();
        Bridge bridge = new Bridge(dir, hubConfig(), "1.21.1", "neoforge", (type, data) -> {
            events.add(type);
            Thread probe = new Thread(() -> lockFree.add(transport.bridge.revision() >= 0
                    && transport.bridge.admit(ALEX, "Alex") != null));
            probe.start();
            try {
                probe.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, b -> transport.attach(b));
        bridges.add(bridge);
        bridge.start();
        bridge.receive("welcome", welcome("atm10", 1));
        assertEquals(1, bridge.revision());
        assertEquals(List.of(Bridge.IDENTITY_CHANGED), events);
        assertEquals(List.of(true), lockFree);
        AdmissionPolicy.Decision decision = bridge.admit(ALEX, "Alex");
        assertFalse(decision.allowed());
        assertNotNull(decision.code());
        assertTrue(transport.last("challenge.bind") != null);
        assertTrue(bridge.admit(STEVE, "Steve").allowed());
    }

    @Test
    void admissionFailsClosedUntilInitialized() throws IOException {
        Bridge bridge = started(hubConfig());
        AdmissionPolicy.Decision decision = bridge.admit(STEVE, "Steve");
        assertFalse(decision.allowed());
        assertNull(decision.code());
        assertEquals(AdmissionPolicy.UNAVAILABLE, decision.reason());
    }

    @Test
    void corruptStandaloneStoreBlocksAdmissionAndWrites() throws IOException {
        Path cache = dir.resolve("cache");
        Files.createDirectories(cache);
        Path file = cache.resolve("discord-" + STEVE_DISCORD + ".json");
        Files.writeString(file, "{garbage");
        Bridge bridge = started(discordConfig());
        bridge.receive("welcome", welcome(null, 0));
        assertNull(transport.last("state.resync"));
        bridge.receive("state.snapshot", chunk("fresh", 0, 0, 1));
        bridge.receive("state.delta", upsert(1, 0, STEVE, STEVE_DISCORD));
        assertEquals(-1, bridge.revision());
        assertFalse(bridge.admit(STEVE, "Steve").allowed());
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(file.resolveSibling(file.getFileName() + ".corrupt")));
        assertTrue(events.isEmpty());
        bridge.close();

        Bridge again = started(discordConfig());
        again.receive("welcome", welcome(null, 0));
        again.receive("state.snapshot", chunk("fresh", 0, 0, 1));
        assertEquals(-1, again.revision());
        assertFalse(Files.exists(file));
    }

    @Test
    void freshStandaloneStoreAcceptsLocalSnapshotAndPersistsVerifySynchronously() throws IOException {
        Bridge bridge = started(discordConfig());
        bridge.receive("welcome", welcome(null, 0));
        bridge.receive("state.snapshot", chunk("fresh", 0, 0, 1));
        bridge.receive("state.delta", upsert(1, 0, STEVE, STEVE_DISCORD));
        assertEquals(1, bridge.revision());
        assertTrue(Files.exists(dir.resolve("cache").resolve("discord-" + STEVE_DISCORD + ".json")));
        bridge.close();
        assertEquals(1, started(discordConfig()).revision());
    }

    @Test
    void corruptHubCacheRecoversThroughAuthoritativeResync() throws IOException {
        Path cache = dir.resolve("cache");
        Files.createDirectories(cache);
        Files.writeString(cache.resolve("hub-atm10.json"), "{garbage");
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", welcome("atm10", 4));
        assertEquals(0, transport.last("state.resync").get("fromRevision").getAsLong());
        bridge.receive("state.snapshot", chunk("s", 4, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertEquals(4, bridge.revision());
        assertTrue(bridge.admit(STEVE, "Steve").allowed());
    }

    @Test
    void globalChatOptOutsPersistAndCorruptFileIsQuarantined() throws IOException {
        Bridge bridge = started(hubConfig());
        assertTrue(bridge.global(STEVE));
        assertFalse(bridge.toggle(STEVE));
        assertFalse(bridge.global(STEVE));
        bridge.close();
        Bridge reloaded = started(hubConfig());
        assertFalse(reloaded.global(STEVE));
        assertTrue(reloaded.toggle(STEVE));
        reloaded.close();

        Files.writeString(dir.resolve("global-chat-optout.json"), "not json");
        Bridge recovered = started(hubConfig());
        assertTrue(recovered.global(STEVE));
        assertTrue(Files.exists(dir.resolve("global-chat-optout.json.corrupt")));
    }

    @Test
    void chatIsForwardedAndRemoteChatHonoursGlobalSwitch() throws IOException {
        Bridge bridge = started(hubConfig());
        JsonObject welcome = welcome("atm10", 0);
        welcome.addProperty("globalChatEnabled", false);
        welcome.addProperty("discordInvite", "https://discord.gg/abc");
        bridge.receive("welcome", welcome);
        events.clear();
        bridge.receive("chat.discord", new JsonObject());
        bridge.receive("chat.remote", new JsonObject());
        assertEquals(List.of("chat.discord"), events);
        assertFalse(bridge.globalEnabled());
        assertFalse(bridge.global(STEVE));
        assertEquals("https://discord.gg/abc", bridge.invite());
    }

    @Test
    void chatUpdatesAreForwardedLikeDiscordChatOnlyInsideAnAcceptedSession() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("chat.edit", new JsonObject());
        bridge.receive("chat.reactions", new JsonObject());
        bridge.receive("chat.linked", new JsonObject());
        assertTrue(events.isEmpty());
        JsonObject welcome = welcome("atm10", 0);
        welcome.addProperty("globalChatEnabled", false);
        bridge.receive("welcome", welcome);
        events.clear();
        bridge.receive("chat.discord", new JsonObject());
        bridge.receive("chat.edit", new JsonObject());
        bridge.receive("chat.reactions", new JsonObject());
        bridge.receive("chat.linked", new JsonObject());
        assertEquals(List.of("chat.discord", "chat.edit", "chat.reactions", "chat.linked"), events);
    }

    @Test
    void serverCommandIsForwardedOnlyInsideAnAcceptedSession() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("server.command", new JsonObject());
        assertTrue(events.isEmpty());
        bridge.receive("welcome", welcome("atm10", 0));
        events.clear();
        bridge.receive("server.command", new JsonObject());
        assertEquals(List.of("server.command"), events);
    }

    @Test
    void configuredRoleGatesApplyToSyncedRoles() throws IOException {
        Config config = hubConfig();
        config.requiredRoleIds = List.of("400000000000000001");
        config.deniedRoleIds = List.of("400000000000000002");
        Bridge bridge = synced(config, 3);
        assertEquals(AdmissionPolicy.ROLE_REQUIRED, bridge.admit(STEVE, "Steve").reason());
        JsonObject roles = new JsonObject();
        roles.addProperty("revision", 4);
        roles.addProperty("prevRevision", 3);
        roles.addProperty("kind", "roles_update");
        roles.addProperty("discordId", STEVE_DISCORD);
        JsonArray granted = new JsonArray();
        granted.add("400000000000000001");
        roles.add("roles", granted);
        bridge.receive("state.delta", roles);
        assertTrue(bridge.admit(STEVE, "Steve").allowed());
    }

    @Test
    void disabledModeHasNoTransportOrCacheAndAdmitsEveryone() throws IOException {
        Bridge bridge = started(new Config());
        assertNull(transport);
        assertFalse(bridge.connected());
        assertFalse(bridge.send("chat.minecraft", new JsonObject()));
        assertTrue(bridge.admit(STEVE, "Steve").allowed());
        assertFalse(Files.exists(dir.resolve("cache")));
        assertFalse(bridge.globalEnabled());
    }

    @Test
    void closeIsIdempotentClosesTransportAndKeepsBootId() throws IOException {
        Bridge bridge = started(hubConfig());
        String bootId = bridge.bootId();
        bridge.close();
        bridge.close();
        assertTrue(transport.closed);
        assertFalse(bridge.connected());
        assertEquals(bootId, started(hubConfig()).bootId());
    }

    @Test
    void hubCanOnlyRelaxWhenLocalAllowsAndRequirementPersistsAcrossRestart() throws IOException {
        Config relaxed = hubConfig();
        relaxed.verificationRequired = false;
        Bridge bridge = started(relaxed);
        bridge.receive("welcome", requirement(welcome("atm10", 2), false));
        bridge.receive("state.snapshot", chunk("s", 2, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertTrue(bridge.admit(ALEX, "Alex").allowed());
        bridge.disconnected();
        assertTrue(bridge.admit(ALEX, "Alex").allowed());
        bridge.close();

        Bridge restarted = started(relaxed);
        assertEquals(2, restarted.revision());
        assertTrue(restarted.admit(ALEX, "Alex").allowed());
        restarted.close();

        Files.delete(dir.resolve("cache").resolve("hub-atm10.requirement.json"));
        Bridge unknown = started(relaxed);
        assertFalse(unknown.admit(ALEX, "Alex").allowed());
        assertTrue(unknown.admit(STEVE, "Steve").allowed());
        unknown.receive("welcome", welcome("atm10", 2));
        assertFalse(unknown.admit(ALEX, "Alex").allowed());
        unknown.receive("welcome", requirement(welcome("atm10", 2), false));
        assertTrue(unknown.admit(ALEX, "Alex").allowed());
    }

    @Test
    void hubRequirementTightensAndSurvivesDisconnectAndRestart() throws IOException {
        Config relaxed = hubConfig();
        relaxed.verificationRequired = false;
        Bridge bridge = started(relaxed);
        bridge.receive("welcome", requirement(welcome("atm10", 2), false));
        bridge.receive("state.snapshot", chunk("s", 2, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertTrue(bridge.admit(ALEX, "Alex").allowed());
        bridge.receive("welcome", requirement(welcome("atm10", 2), true));
        assertFalse(bridge.admit(ALEX, "Alex").allowed());
        bridge.disconnected();
        assertFalse(bridge.admit(ALEX, "Alex").allowed());
        bridge.close();
        assertFalse(started(relaxed).admit(ALEX, "Alex").allowed());
    }

    @Test
    void hubCannotRelaxLocalRequirementAndMismatchedWelcomeIsIgnored() throws IOException {
        Bridge bridge = started(hubConfig());
        bridge.receive("welcome", requirement(welcome("atm10", 2), false));
        bridge.receive("state.snapshot", chunk("s", 2, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertFalse(bridge.admit(ALEX, "Alex").allowed());
        bridge.close();
        Files.delete(dir.resolve("cache").resolve("hub-atm10.requirement.json"));

        Config relaxed = hubConfig();
        relaxed.verificationRequired = false;
        Bridge other = started(relaxed);
        other.receive("welcome", requirement(welcome("other", 2), false));
        assertTrue(other.required());
    }

    @Test
    void admitNeitherTakesTheReceiveLockNorTouchesDisk() throws Exception {
        Bridge bridge = synced(hubConfig(), 1);
        Field field = Bridge.class.getDeclaredField("lock");
        field.setAccessible(true);
        Object lock = field.get(bridge);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (lock) {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS));
            Path cache = dir.resolve("cache");
            try (var files = Files.list(cache)) {
                files.forEach(file -> file.toFile().setReadable(false));
            }
            CompletableFuture<Boolean> admitted = CompletableFuture.supplyAsync(() -> bridge.admit(STEVE, "Steve").allowed());
            assertTrue(admitted.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            holder.join();
            try (var files = Files.list(dir.resolve("cache"))) {
                files.forEach(file -> file.toFile().setReadable(true));
            }
        }
    }

    private static JsonObject requirement(JsonObject welcome, boolean required) {
        welcome.addProperty("verificationRequired", required);
        return welcome;
    }

    private Bridge synced(Config config, long revision) throws IOException {
        Bridge bridge = started(config);
        bridge.receive("welcome", welcome("atm10", revision));
        bridge.receive("state.snapshot", chunk("init", revision, 0, 1, link(STEVE, STEVE_DISCORD)));
        assertEquals(revision, bridge.revision());
        events.clear();
        return bridge;
    }

    private Bridge started(Config config) throws IOException {
        transport = null;
        BiConsumer<String, JsonObject> inbound = (type, data) -> events.add(type);
        Bridge bridge = new Bridge(dir, config, "1.21.1", "neoforge", inbound, b -> {
            transport = new FakeTransport();
            return transport.attach(b);
        });
        bridges.add(bridge);
        bridge.start();
        return bridge;
    }

    private static Config hubConfig() {
        Config config = new Config();
        config.mode = "hub";
        config.hubUrl = "wss://hub.example/mc-link/ws";
        config.hubToken = "secret";
        config.serverId = "atm10";
        return config;
    }

    private static Config discordConfig() {
        Config config = new Config();
        config.mode = "discord";
        config.botToken = "secret";
        config.guildId = STEVE_DISCORD;
        config.channelId = ALEX_DISCORD;
        return config;
    }

    private static JsonObject welcome(String serverId, long revision) {
        JsonObject data = new JsonObject();
        data.addProperty("protocolVersion", 1);
        if (serverId != null) {
            data.addProperty("serverId", serverId);
        }
        data.addProperty("currentRevision", revision);
        data.addProperty("challengePoolSize", 8);
        return data;
    }

    private static JsonObject link(UUID uuid, String discordId) {
        JsonObject link = new JsonObject();
        link.addProperty("uuid", uuid.toString());
        link.addProperty("discordId", discordId);
        link.addProperty("lastName", "player");
        link.add("roles", new JsonArray());
        link.addProperty("banned", false);
        return link;
    }

    private static JsonObject chunk(String id, long revision, int index, int count, JsonObject... links) {
        JsonObject data = new JsonObject();
        data.addProperty("snapshotId", id);
        data.addProperty("revision", revision);
        data.addProperty("chunkIndex", index);
        data.addProperty("chunkCount", count);
        JsonArray array = new JsonArray();
        for (JsonObject link : links) {
            array.add(link);
        }
        data.add("links", array);
        data.add("bans", new JsonArray());
        return data;
    }

    private static JsonObject upsert(long revision, long previous, UUID uuid, String discordId) {
        JsonObject data = link(uuid, discordId);
        data.addProperty("revision", revision);
        data.addProperty("prevRevision", previous);
        data.addProperty("kind", "link_upsert");
        return data;
    }

    private static JsonObject removal(long revision, long previous, String discordId) {
        JsonObject data = new JsonObject();
        data.addProperty("revision", revision);
        data.addProperty("prevRevision", previous);
        data.addProperty("kind", "link_remove");
        data.addProperty("discordId", discordId);
        return data;
    }

    private static JsonObject reserved(int count) {
        JsonArray challenges = new JsonArray();
        for (int i = 0; i < count; i++) {
            JsonObject challenge = new JsonObject();
            challenge.addProperty("challengeId", UUID.randomUUID().toString());
            challenge.addProperty("code", String.format("%06d", 100_000 + i));
            challenge.addProperty("expiresAt", System.currentTimeMillis() + 300_000);
            challenges.add(challenge);
        }
        JsonObject data = new JsonObject();
        data.add("challenges", challenges);
        return data;
    }

    static final class FakeTransport implements Transport {
        final List<Object[]> sent = new ArrayList<>();
        Bridge bridge;
        BiConsumer<String, JsonObject> responder = (type, data) -> {
        };
        boolean closed;

        FakeTransport attach(Bridge owner) {
            bridge = owner;
            return this;
        }

        @Override
        public void start() {
        }

        @Override
        public boolean send(String type, JsonObject data) {
            sent.add(new Object[]{type, data});
            responder.accept(type, data);
            return !closed;
        }

        @Override
        public boolean connected() {
            return !closed;
        }

        @Override
        public void close() {
            closed = true;
        }

        JsonObject last(String type) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (type.equals(sent.get(i)[0])) {
                    return (JsonObject) sent.get(i)[1];
                }
            }
            return null;
        }
    }
}
