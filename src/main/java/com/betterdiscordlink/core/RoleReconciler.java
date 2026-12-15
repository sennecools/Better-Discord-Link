package com.betterdiscordlink.core;

import com.google.gson.JsonObject;
import java.time.Duration;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;

/** Applies configured Discord role mappings as provider grants, one serialized state machine per grant. */
public final class RoleReconciler implements AutoCloseable {
    private static final Set<String> PROVIDERS = Set.of("ftbranks", "luckperms");
    private static final Duration DEFAULT_RETRY = Duration.ofSeconds(2);
    private static final Duration MAX_RETRY = Duration.ofMinutes(5);
    private static final Duration DEFAULT_CLOSE_GRACE = Duration.ofSeconds(2);
    // FTB Ranks settles on the server thread, which is blocked in shutdown while close() runs.
    private static final Set<String> SETTLE_ON_CLOSE = Set.of("luckperms");
    private static final System.Logger LOGGER = System.getLogger(RoleReconciler.class.getName());

    @FunctionalInterface
    public interface Provider {
        CompletableFuture<Boolean> change(UUID uuid, String lastName, String provider, String grant, boolean add);
    }

    private record Key(UUID uuid, String provider, String grant) {
        String entry() {
            return provider + ":" + grant;
        }
    }

    private static final class Slot {
        boolean desired;
        String name;
        long revision;
        boolean running;
        boolean unrecorded;
        int failures;
        ScheduledFuture<?> retry;
        CompletableFuture<Void> settled;
    }

    private final GrantLedger ledger;
    private final Provider provider;
    private final BiConsumer<String, JsonObject> send;
    private final Duration retryBase;
    private final Duration closeGrace;
    private final ScheduledExecutorService executor;
    private final Map<Key, Slot> slots = new HashMap<>();
    private volatile boolean closing;

    public RoleReconciler(GrantLedger ledger, Provider provider, BiConsumer<String, JsonObject> send) {
        this(ledger, provider, send, DEFAULT_RETRY, DEFAULT_CLOSE_GRACE);
    }

    RoleReconciler(GrantLedger ledger, Provider provider, BiConsumer<String, JsonObject> send, Duration retryBase,
            Duration closeGrace) {
        this.ledger = ledger;
        this.provider = provider;
        this.send = send;
        this.retryBase = retryBase;
        this.closeGrace = closeGrace;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "BetterDiscordLink-RoleReconciler");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void reconcile(IdentitySnapshot snapshot, Map<String, List<String>> roleMappings) {
        if (closing || snapshot == null || snapshot.revision() < 0) {
            return;
        }
        Map<String, List<String>> mappings = copy(roleMappings);
        try {
            executor.execute(() -> plan(snapshot, mappings));
        } catch (RejectedExecutionException ignored) {
            // Lost the race with close(); the next start reconciles from the ledger.
        }
    }

    /** Stops new work and gives in-flight LuckPerms changes a bounded grace to settle into the ledger. */
    @Override
    public synchronized void close() {
        if (closing) {
            return;
        }
        closing = true;
        long deadline = System.nanoTime() + closeGrace.toNanos();
        CompletableFuture<List<CompletableFuture<Void>>> inFlight = new CompletableFuture<>();
        try {
            executor.execute(() -> inFlight.complete(drain()));
        } catch (RejectedExecutionException e) {
            inFlight.complete(List.of());
        }
        int unsettled = -1;
        try {
            List<CompletableFuture<Void>> pending = inFlight.get(remaining(deadline), TimeUnit.NANOSECONDS);
            unsettled = pending.size();
            CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                    .get(remaining(deadline), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Role sync stopped before {0} LuckPerms change(s) settled. Check grant ownership on restart.",
                    unsettled < 0 ? "pending" : String.valueOf(unsettled));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException ignored) {
            // Every change settled; failures were already reported as sync.result.
        } finally {
            executor.shutdownNow();
        }
    }

    private List<CompletableFuture<Void>> drain() {
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        slots.forEach((key, slot) -> {
            if (slot.retry != null) {
                slot.retry.cancel(false);
                slot.retry = null;
            }
            if (slot.running && SETTLE_ON_CLOSE.contains(key.provider())) {
                pending.add(slot.settled);
            }
        });
        return pending;
    }

    private static long remaining(long deadline) {
        return Math.max(0, deadline - System.nanoTime());
    }

    private void plan(IdentitySnapshot snapshot, Map<String, List<String>> mappings) {
        if (closing) {
            return;
        }
        Map<Key, String> desired = new HashMap<>();
        snapshot.links().forEach((uuid, link) -> {
            for (String role : link.roles()) {
                for (String entry : mappings.getOrDefault(role, List.of())) {
                    Key key = parse(uuid, entry);
                    if (key != null) {
                        desired.put(key, link.lastName());
                    }
                }
            }
        });

        Set<Key> keys = new HashSet<>(desired.keySet());
        keys.addAll(slots.keySet());
        ledger.owned().forEach((uuid, grants) -> grants.forEach(entry -> {
            Key key = parse(uuid, entry);
            if (key != null) {
                keys.add(key);
            }
        }));

        for (Key key : keys) {
            IdentitySnapshot.Link link = snapshot.links().get(key.uuid());
            String name = link != null ? link.lastName() : ledger.name(key.uuid());
            boolean want = desired.containsKey(key);
            Slot slot = slots.get(key);
            if (slot == null) {
                if (want == ledger.owns(key.uuid(), key.entry())) {
                    continue;
                }
                slot = new Slot();
                slots.put(key, slot);
            }
            slot.desired = want;
            slot.name = name;
            slot.revision = snapshot.revision();
            if (slot.retry != null) {
                slot.retry.cancel(false);
                slot.retry = null;
                slot.failures = 0;
            }
            if (!slot.running) {
                run(key, slot);
            }
        }
    }

    private void run(Key key, Slot slot) {
        boolean want = slot.desired;
        if (!slot.unrecorded && want == ledger.owns(key.uuid(), key.entry())) {
            slots.remove(key);
            return;
        }
        long revision = slot.revision;
        slot.running = true;
        CompletableFuture<Boolean> change;
        try {
            change = provider.change(key.uuid(), slot.name, key.provider(), key.grant(), want);
        } catch (RuntimeException e) {
            change = CompletableFuture.failedFuture(e);
        }
        if (change == null) {
            change = CompletableFuture.failedFuture(new IllegalStateException("Provider returned no result"));
        }
        slot.settled = change.handleAsync((changed, error) -> {
            complete(key, slot, want, revision, changed, error);
            return null;
        }, executor);
    }

    private void complete(Key key, Slot slot, boolean want, long revision, Boolean changed, Throwable error) {
        slot.running = false;
        if (error == null && changed == null) {
            error = new IllegalStateException("Provider returned no result");
        }
        if (error == null) {
            boolean ours = want && (changed || slot.unrecorded);
            try {
                if (!want) {
                    ledger.remove(key.uuid(), key.entry());
                    slot.unrecorded = false;
                } else if (ours) {
                    ledger.add(key.uuid(), slot.name, key.entry());
                    slot.unrecorded = false;
                }
            } catch (Exception e) {
                slot.unrecorded = ours;
                error = e;
            }
        }
        result(key, revision, error);
        if (closing) {
            return;
        }
        if (error == null) {
            slot.failures = 0;
            if (slot.desired == want) {
                slots.remove(key);
            } else {
                run(key, slot);
            }
            return;
        }
        if (slot.desired != want) {
            run(key, slot);
            return;
        }
        long delay = Math.min(MAX_RETRY.toMillis(), retryBase.toMillis() << Math.min(slot.failures, 16));
        slot.failures++;
        slot.retry = executor.schedule(() -> {
            slot.retry = null;
            if (!closing && slots.get(key) == slot && !slot.running) {
                run(key, slot);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void result(Key key, long revision, Throwable error) {
        JsonObject data = new JsonObject();
        data.addProperty("uuid", key.uuid().toString());
        data.addProperty("provider", key.provider());
        data.addProperty("appliedRevision", revision);
        data.addProperty("ok", error == null);
        data.addProperty("error", error == null ? null : describe(error));
        try {
            send.accept("sync.result", data);
        } catch (RuntimeException ignored) {
            // A dropped status report must never stall reconciliation.
        }
    }

    private static String describe(Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
    }

    private static Key parse(UUID uuid, String entry) {
        if (entry == null) {
            return null;
        }
        int split = entry.indexOf(':');
        if (split <= 0 || split == entry.length() - 1) {
            return null;
        }
        String providerId = entry.substring(0, split).trim().toLowerCase(Locale.ROOT);
        String grant = entry.substring(split + 1).trim();
        if (!PROVIDERS.contains(providerId) || grant.isEmpty()) {
            return null;
        }
        return new Key(uuid, providerId, grant);
    }

    private static Map<String, List<String>> copy(Map<String, List<String>> roleMappings) {
        Map<String, List<String>> copy = new HashMap<>();
        if (roleMappings != null) {
            roleMappings.forEach((role, grants) -> {
                if (role != null && grants != null) {
                    copy.put(role, grants.stream().filter(grant -> grant != null).toList());
                }
            });
        }
        return copy;
    }
}
