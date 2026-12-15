package com.betterdiscordlink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoleReconcilerTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Map<String, List<String>> MAPPINGS = Map.of(
            "100", List.of("ftbranks:vip", "luckperms:donor"),
            "200", List.of("ftbranks:mod", "bogus:thing", "nocolon"));

    @TempDir
    Path dir;

    private final FakeProvider provider = new FakeProvider();
    private final LinkedBlockingQueue<JsonObject> results = new LinkedBlockingQueue<>();
    private GrantLedger ledger;
    private RoleReconciler reconciler;

    private void start() throws IOException {
        start(Duration.ofMillis(10), Duration.ofSeconds(10));
    }

    private void start(Duration retryBase, Duration closeGrace) throws IOException {
        ledger = new GrantLedger(dir.resolve("grants.json"));
        reconciler = new RoleReconciler(ledger, provider, (type, data) -> {
            assertEquals("sync.result", type);
            results.add(data);
        }, retryBase, closeGrace);
    }

    @AfterEach
    void stop() {
        if (reconciler != null) {
            reconciler.close();
        }
    }

    @Test
    void appliesMappedGrantsAndRecordsOwnership() throws Exception {
        start();
        reconciler.reconcile(snapshot(5, link(STEVE, "Steve", "100")), MAPPINGS);

        List<JsonObject> done = await(2);
        assertTrue(provider.has(STEVE, "ftbranks:vip"));
        assertTrue(provider.has(STEVE, "luckperms:donor"));
        assertTrue(ledger.owns(STEVE, "ftbranks:vip"));
        assertTrue(ledger.owns(STEVE, "luckperms:donor"));
        for (JsonObject result : done) {
            assertEquals(STEVE.toString(), result.get("uuid").getAsString());
            assertEquals(5, result.get("appliedRevision").getAsLong());
            assertTrue(result.get("ok").getAsBoolean());
            assertTrue(result.get("error").isJsonNull());
        }
        assertEquals("Steve", provider.names.get(STEVE));
    }

    @Test
    void invalidMappingEntriesAreIgnored() throws Exception {
        start();
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "200")), MAPPINGS);
        await(1);
        assertEquals(List.of("add " + STEVE + " ftbranks:mod"), provider.calls);
    }

    @Test
    void manualGrantIsNeverOwnedOrRevoked() throws Exception {
        start();
        provider.present.add(STEVE + "|ftbranks:vip");
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "100")), MAPPINGS);
        await(2);
        assertFalse(ledger.owns(STEVE, "ftbranks:vip"));
        assertTrue(ledger.owns(STEVE, "luckperms:donor"));

        reconciler.reconcile(snapshot(2, link(STEVE, "Steve")), MAPPINGS);
        await(1);
        assertTrue(provider.has(STEVE, "ftbranks:vip"));
        assertFalse(provider.has(STEVE, "luckperms:donor"));
        assertTrue(ledger.owned().isEmpty());
    }

    @Test
    void untouchedGrantsOfOtherPlayersAndPerksStay() throws Exception {
        start();
        provider.present.add(ALEX + "|luckperms:leveling.star");
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "200")), MAPPINGS);
        await(1);
        reconciler.reconcile(snapshot(2), MAPPINGS);
        await(1);
        assertTrue(provider.has(ALEX, "luckperms:leveling.star"));
        assertFalse(provider.calls.stream().anyMatch(call -> call.contains(ALEX.toString())));
    }

    @Test
    void unknownSnapshotNeverWipes() throws Exception {
        start();
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "100")), MAPPINGS);
        await(2);
        int calls = provider.calls.size();

        reconciler.reconcile(IdentitySnapshot.empty(), MAPPINGS);
        reconciler.reconcile(null, MAPPINGS);
        reconciler.reconcile(snapshot(2, link(STEVE, "Steve", "100"), link(ALEX, "Alex", "200")), MAPPINGS);
        await(1);

        assertEquals(calls + 1, provider.calls.size());
        assertTrue(ledger.owns(STEVE, "ftbranks:vip"));
        assertTrue(provider.has(STEVE, "ftbranks:vip"));
    }

    @Test
    void unlinkRevokesOwnedGrantsUsingRecordedName() throws Exception {
        start();
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "100")), MAPPINGS);
        await(2);
        provider.names.clear();

        reconciler.reconcile(snapshot(2), MAPPINGS);
        List<JsonObject> done = await(2);

        assertFalse(provider.has(STEVE, "ftbranks:vip"));
        assertFalse(provider.has(STEVE, "luckperms:donor"));
        assertTrue(ledger.owned().isEmpty());
        assertEquals("Steve", provider.names.get(STEVE));
        assertEquals(2, done.get(0).get("appliedRevision").getAsLong());
    }

    @Test
    void ownershipSurvivesRestartAndRevokesRemovedMapping() throws Exception {
        start();
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "100")), MAPPINGS);
        await(2);
        reconciler.close();

        start();
        reconciler.reconcile(snapshot(2, link(STEVE, "Steve", "100")),
                Map.of("100", List.of("ftbranks:vip")));
        await(1);
        assertTrue(provider.has(STEVE, "ftbranks:vip"));
        assertFalse(provider.has(STEVE, "luckperms:donor"));
        assertEquals(Map.of(STEVE, Set.of("ftbranks:vip")), ledger.owned());
    }

    @Test
    void providerFailuresAreReportedAndRetried() throws Exception {
        start();
        provider.failures.set(2);
        reconciler.reconcile(snapshot(3, link(STEVE, "Steve", "200")), MAPPINGS);

        JsonObject first = await(1).get(0);
        assertFalse(first.get("ok").getAsBoolean());
        assertEquals("ftbranks", first.get("provider").getAsString());
        assertEquals("provider offline", first.get("error").getAsString());
        assertFalse(await(1).get(0).get("ok").getAsBoolean());
        assertTrue(await(1).get(0).get("ok").getAsBoolean());
        assertTrue(ledger.owns(STEVE, "ftbranks:mod"));
        assertTrue(provider.has(STEVE, "ftbranks:mod"));
    }

    @Test
    void changesToOneGrantAreSerialized() throws Exception {
        start();
        provider.hold = new CompletableFuture<>();
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "200")), MAPPINGS);
        reconciler.reconcile(snapshot(2, link(STEVE, "Steve")), MAPPINGS);
        reconciler.reconcile(snapshot(3, link(STEVE, "Steve", "200")), MAPPINGS);
        reconciler.reconcile(snapshot(4, link(STEVE, "Steve")), MAPPINGS);
        assertNull(results.poll(100, TimeUnit.MILLISECONDS));
        assertEquals(1, provider.calls.size());

        provider.hold.complete(null);
        await(2);
        assertEquals(List.of("add " + STEVE + " ftbranks:mod", "remove " + STEVE + " ftbranks:mod"), provider.calls);
        assertFalse(provider.has(STEVE, "ftbranks:mod"));
        assertTrue(ledger.owned().isEmpty());
        assertEquals(1, provider.maxConcurrent.get());
    }

    @Test
    void closeLetsInFlightLuckPermsSettleButNeverWaitsForFtb() throws Exception {
        start(Duration.ofMillis(10), Duration.ofSeconds(30));
        CompletableFuture<Void> luckPerms = new CompletableFuture<>();
        provider.holdBy.put("luckperms", luckPerms);
        provider.holdBy.put("ftbranks", new CompletableFuture<>());
        reconciler.reconcile(snapshot(7, link(STEVE, "Steve", "100")), MAPPINGS);
        assertTrue(provider.started.tryAcquire(2, 5, TimeUnit.SECONDS));

        Thread closer = new Thread(reconciler::close);
        closer.start();
        luckPerms.complete(null);
        closer.join(10_000);

        assertFalse(closer.isAlive());
        assertTrue(ledger.owns(STEVE, "luckperms:donor"));
        assertFalse(ledger.owns(STEVE, "ftbranks:vip"));
        JsonObject settled = await(1).get(0);
        assertEquals("luckperms", settled.get("provider").getAsString());
        assertEquals(7, settled.get("appliedRevision").getAsLong());
        assertTrue(new GrantLedger(dir.resolve("grants.json")).owns(STEVE, "luckperms:donor"));
    }

    @Test
    void closeGivesUpAfterGraceAndRejectsNewWork() throws Exception {
        start(Duration.ofMillis(10), Duration.ofMillis(200));
        CompletableFuture<Void> luckPerms = new CompletableFuture<>();
        provider.holdBy.put("luckperms", luckPerms);
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "100")), Map.of("100", List.of("luckperms:donor")));
        assertTrue(provider.started.tryAcquire(1, 5, TimeUnit.SECONDS));

        long started = System.nanoTime();
        reconciler.close();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsed >= 150 && elapsed < 5_000, "close took " + elapsed + "ms");
        reconciler.close();

        luckPerms.complete(null);
        reconciler.reconcile(snapshot(2, link(ALEX, "Alex", "200")), MAPPINGS);
        assertEquals(1, provider.calls.size());
        assertFalse(ledger.owns(STEVE, "luckperms:donor"));
        assertNull(results.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test
    void closeStopsPendingRetries() throws Exception {
        start(Duration.ofMillis(300), Duration.ofSeconds(10));
        provider.failures.set(1);
        reconciler.reconcile(snapshot(1, link(STEVE, "Steve", "200")), MAPPINGS);
        assertFalse(await(1).get(0).get("ok").getAsBoolean());

        reconciler.close();
        assertNull(results.poll(600, TimeUnit.MILLISECONDS));
        assertEquals(1, provider.calls.size());
    }

    private List<JsonObject> await(int count) throws InterruptedException {
        List<JsonObject> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            JsonObject result = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(result, "timed out waiting for sync.result " + (i + 1) + "/" + count);
            out.add(result);
        }
        return out;
    }

    private static IdentitySnapshot snapshot(long revision, IdentitySnapshot.Link... links) {
        Map<UUID, IdentitySnapshot.Link> map = new ConcurrentHashMap<>();
        for (IdentitySnapshot.Link link : links) {
            map.put(link.uuid(), link);
        }
        return new IdentitySnapshot(revision, map, Set.of());
    }

    private static IdentitySnapshot.Link link(UUID uuid, String name, String... roles) {
        return new IdentitySnapshot.Link(uuid, "4242" + uuid.getLeastSignificantBits(), name, Set.of(roles), false);
    }

    private static final class FakeProvider implements RoleReconciler.Provider {
        final Set<String> present = ConcurrentHashMap.newKeySet();
        final List<String> calls = new CopyOnWriteArrayList<>();
        final Map<UUID, String> names = new ConcurrentHashMap<>();
        final AtomicInteger failures = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxConcurrent = new AtomicInteger();
        final Map<String, CompletableFuture<Void>> holdBy = new ConcurrentHashMap<>();
        final Semaphore started = new Semaphore(0);
        volatile CompletableFuture<Void> hold;

        boolean has(UUID uuid, String grant) {
            return present.contains(uuid + "|" + grant);
        }

        @Override
        public CompletableFuture<Boolean> change(UUID uuid, String lastName, String provider, String grant,
                boolean add) {
            calls.add((add ? "add " : "remove ") + uuid + " " + provider + ":" + grant);
            names.put(uuid, lastName);
            maxConcurrent.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            CompletableFuture<Void> gate = holdBy.getOrDefault(provider,
                    hold == null ? CompletableFuture.completedFuture(null) : hold);
            started.release();
            return gate.thenApply(ignored -> {
                inFlight.decrementAndGet();
                if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                    throw new IllegalStateException("provider offline");
                }
                String key = uuid + "|" + provider + ":" + grant;
                return add ? present.add(key) : present.remove(key);
            });
        }
    }
}
