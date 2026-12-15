package com.betterdiscordlink.integration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HooksTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final Queue<Runnable> serverQueue = new ArrayDeque<>();
    private boolean onServerThread;

    @AfterEach
    void reset() {
        Stubs.RanksApi.manager = null;
        Stubs.LuckPermsProvider.instance = null;
        Stubs.LevelingApi.VIEWS.clear();
    }

    @Test
    void missingModsFailGrantsAndSkipDecoration() {
        Hooks hooks = hooks(Stubs.NONE, uuid -> null);

        assertCause(IllegalStateException.class, hooks.change(STEVE, "Steve", "ftbranks", "vip", true));
        assertCause(IllegalStateException.class, hooks.change(STEVE, "Steve", "luckperms", "donor", true));
        assertCause(IllegalArgumentException.class, hooks.change(STEVE, "Steve", "other", "x", true));

        JsonObject data = new JsonObject();
        hooks.decorate(STEVE, null, data);
        assertTrue(data.isEmpty());
    }

    @Test
    void ftbRanksChangesHopToTheServerThread() throws Exception {
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        Stubs.FakeRank vip = new Stubs.FakeRank("VIP");
        manager.ranks.put("vip", vip);
        Stubs.RanksApi.manager = manager;
        Hooks hooks = hooks(Stubs.RanksApi.classes(), uuid -> null);

        CompletableFuture<Boolean> queued = hooks.change(STEVE, "Steve", "ftbranks", "vip", true);
        assertFalse(queued.isDone());
        assertTrue(vip.members.isEmpty());
        serverQueue.remove().run();
        assertTrue(queued.get(5, TimeUnit.SECONDS));
        assertEquals(Set.of(new GameProfile(STEVE, "Steve")), vip.members);

        onServerThread = true;
        assertFalse(hooks.change(STEVE, "Steve", "ftbranks", "vip", true).get(5, TimeUnit.SECONDS));
        assertTrue(serverQueue.isEmpty());
    }

    @Test
    void ftbRanksPrefersTheOnlineProfile() throws Exception {
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        Stubs.FakeRank vip = new Stubs.FakeRank("VIP");
        manager.ranks.put("vip", vip);
        Stubs.RanksApi.manager = manager;
        GameProfile online = new GameProfile(STEVE, "Renamed");
        Hooks hooks = hooks(Stubs.RanksApi.classes(), uuid -> uuid.equals(STEVE) ? online : null);
        onServerThread = true;

        assertTrue(hooks.change(STEVE, "Steve", "ftbranks", "vip", true).get(5, TimeUnit.SECONDS));
        assertEquals(Set.of(online), vip.members);
    }

    @Test
    void decorateKeepsColouredRankAndDropsItFromTheDisplayName() {
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        Stubs.RanksApi.manager = manager;
        manager.playerRanks.add(new Stubs.FakeRank("&c[Owner]"));
        Hooks hooks = hooks(all(), uuid -> null);

        JsonObject data = new JsonObject();
        data.addProperty("name", "senne1009");
        data.addProperty("displayName", "[Owner] senne1009");
        hooks.decorate(STEVE, null, data);
        assertEquals("&c[Owner]", data.get("rank").getAsString());
        assertEquals("senne1009", data.get("displayName").getAsString());
    }

    @Test
    void decorateCombinesLevelingAndRankFallback() {
        Stubs.LevelingApi.VIEWS.put(STEVE, new Stubs.View(7, "✦"));
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        Stubs.RanksApi.manager = manager;
        Stubs.FakeLuckPerms luckPerms = new Stubs.FakeLuckPerms();
        Stubs.FakeUser user = new Stubs.FakeUser();
        user.primary = "admin";
        luckPerms.users.put(STEVE, user);
        Stubs.LuckPermsProvider.instance = luckPerms;
        Hooks hooks = hooks(all(), uuid -> null);

        JsonObject data = new JsonObject();
        hooks.decorate(STEVE, null, data);
        assertEquals(7, data.get("level").getAsInt());
        assertEquals("✦", data.get("starIcon").getAsString());
        assertEquals("admin", data.get("rank").getAsString());

        manager.playerRanks.add(new Stubs.FakeRank("Owner"));
        JsonObject ranked = new JsonObject();
        hooks.decorate(STEVE, null, ranked);
        assertEquals("Owner", ranked.get("rank").getAsString());
    }

    @Test
    void closeFailsQueuedAndNewChanges() {
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        manager.ranks.put("vip", new Stubs.FakeRank("VIP"));
        Stubs.RanksApi.manager = manager;
        Hooks hooks = hooks(Stubs.RanksApi.classes(), uuid -> null);

        CompletableFuture<Boolean> queued = hooks.change(STEVE, "Steve", "ftbranks", "vip", true);
        hooks.close();
        assertCause(IllegalStateException.class, queued);
        serverQueue.remove().run();
        assertCause(IllegalStateException.class, queued);
        assertCause(IllegalStateException.class, hooks.change(STEVE, "Steve", "ftbranks", "vip", true));

        JsonObject data = new JsonObject();
        hooks.decorate(STEVE, null, data);
        assertTrue(data.isEmpty());
    }

    @Test
    void rejectedContinuationAfterShutdownStaysContained() {
        Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
        manager.ranks.put("vip", new Stubs.FakeRank("VIP"));
        Stubs.RanksApi.manager = manager;
        Hooks hooks = hooks(Stubs.RanksApi.classes(), uuid -> null);
        ExecutorService reconciler = Executors.newSingleThreadExecutor();
        reconciler.shutdownNow();

        CompletableFuture<Boolean> queued = hooks.change(STEVE, "Steve", "ftbranks", "vip", true);
        queued.whenCompleteAsync((changed, error) -> { }, reconciler);
        Runnable task = serverQueue.remove();
        assertDoesNotThrow(task::run);
        assertTrue(queued.isDone());

        CompletableFuture<Boolean> closing = hooks.change(STEVE, "Steve", "ftbranks", "vip", false);
        closing.whenCompleteAsync((changed, error) -> { }, reconciler);
        assertDoesNotThrow(hooks::close);
    }

    private Hooks hooks(Reflect.Classes classes, Function<UUID, GameProfile> online) {
        return Hooks.load(classes, serverQueue::add, () -> onServerThread, online);
    }

    private static Reflect.Classes all() {
        Reflect.Classes leveling = Stubs.LevelingApi.classes();
        Reflect.Classes ranks = Stubs.RanksApi.classes();
        Reflect.Classes luckPerms = Stubs.LuckPermsProvider.classes();
        return name -> {
            for (Reflect.Classes classes : List.of(leveling, ranks, luckPerms)) {
                try {
                    return classes.find(name);
                } catch (ClassNotFoundException ignored) {
                    // try the next stub set
                }
            }
            throw new ClassNotFoundException(name);
        };
    }

    private static void assertCause(Class<? extends Throwable> type, CompletableFuture<Boolean> future) {
        assertTrue(future.isDone());
        ExecutionException error = assertThrows(ExecutionException.class, future::get);
        assertInstanceOf(type, error.getCause());
    }
}
