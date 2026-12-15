package com.betterdiscordlink.integration;

import com.betterdiscordlink.core.RankText;
import com.betterdiscordlink.core.RoleReconciler;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** Loader-agnostic core of {@link Integrations}: provider dispatch and chat decoration over the optional hooks. */
final class Hooks implements RoleReconciler.Provider {
    private final LevelingHook leveling;
    private final FtbRanksHook ftbRanks;
    private final LuckPermsHook luckPerms;
    private final Executor serverThread;
    private final BooleanSupplier onServerThread;
    private final Function<UUID, GameProfile> onlineProfile;
    private final Set<CompletableFuture<Boolean>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    Hooks(LevelingHook leveling, FtbRanksHook ftbRanks, LuckPermsHook luckPerms, Executor serverThread,
          BooleanSupplier onServerThread, Function<UUID, GameProfile> onlineProfile) {
        this.leveling = leveling;
        this.ftbRanks = ftbRanks;
        this.luckPerms = luckPerms;
        this.serverThread = serverThread;
        this.onServerThread = onServerThread;
        this.onlineProfile = onlineProfile;
    }

    static Hooks load(Reflect.Classes classes, Executor serverThread, BooleanSupplier onServerThread,
                      Function<UUID, GameProfile> onlineProfile) {
        return new Hooks(LevelingHook.load(classes), FtbRanksHook.load(classes), LuckPermsHook.load(classes),
                serverThread, onServerThread, onlineProfile);
    }

    @Override
    public CompletableFuture<Boolean> change(UUID uuid, String lastName, String provider, String grant, boolean add) {
        if (closed) {
            return CompletableFuture.failedFuture(closedError());
        }
        return track(switch (provider) {
            case "ftbranks" -> ftbRanks == null
                    ? unavailable("FTB Ranks")
                    : onServer(() -> ftbRanks.change(profile(uuid, lastName), grant, add));
            case "luckperms" -> luckPerms == null ? unavailable("LuckPerms") : luckPerms.change(uuid, grant, add);
            default -> CompletableFuture.failedFuture(new IllegalArgumentException("Unknown provider " + provider));
        });
    }

    private CompletableFuture<Boolean> track(CompletableFuture<Boolean> source) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        pending.add(result);
        source.whenComplete((changed, error) -> settle(result, changed, error));
        if (closed) {
            settle(result, null, closedError());
        }
        return result;
    }

    private void settle(CompletableFuture<Boolean> result, Boolean changed, Throwable error) {
        pending.remove(result);
        try {
            if (error != null) {
                result.completeExceptionally(error);
            } else {
                result.complete(changed);
            }
        } catch (RuntimeException dependent) {
            // A closed reconciler rejects its continuation; that must not escape into the server or LuckPerms thread.
            Reflect.LOGGER.debug("Dropped a role grant result after shutdown", dependent);
        }
    }

    private static IllegalStateException closedError() {
        return new IllegalStateException("Integrations are closed");
    }

    void decorate(UUID uuid, Object player, JsonObject data) {
        if (closed) {
            return;
        }
        if (leveling != null) {
            leveling.decorate(uuid, data);
        }
        String rank = ftbRanks == null ? null : ftbRanks.rank(player);
        if ((rank == null || rank.isBlank()) && luckPerms != null) {
            rank = luckPerms.primaryGroup(uuid);
        }
        if (rank != null && !rank.isBlank()) {
            data.addProperty("rank", rank.strip());
            dropRankFromDisplayName(data, rank);
        }
    }

    /** FTB Ranks name_format puts the rank into the display name; the wire carries it only in {@code rank}. */
    private static void dropRankFromDisplayName(JsonObject data, String rank) {
        if (!(data.get("displayName") instanceof JsonPrimitive shown) || !shown.isString()) {
            return;
        }
        String bare = RankText.withoutRank(shown.getAsString(), rank);
        if (bare.isEmpty() && data.get("name") instanceof JsonPrimitive name && name.isString()) {
            bare = name.getAsString();
        }
        data.addProperty("displayName", bare);
    }

    void close() {
        closed = true;
        for (CompletableFuture<Boolean> result : List.copyOf(pending)) {
            settle(result, null, closedError());
        }
    }

    private CompletableFuture<Boolean> onServer(Supplier<Boolean> task) {
        try {
            if (onServerThread.getAsBoolean()) {
                return CompletableFuture.completedFuture(task.get());
            }
            return CompletableFuture.supplyAsync(() -> {
                if (closed) {
                    throw new IllegalStateException("Integrations are closed");
                }
                return task.get();
            }, serverThread);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private GameProfile profile(UUID uuid, String lastName) {
        GameProfile online = onlineProfile.apply(uuid);
        if (online != null) {
            return online;
        }
        return new GameProfile(uuid, lastName == null ? "" : lastName);
    }

    private CompletableFuture<Boolean> unavailable(String mod) {
        return CompletableFuture.failedFuture(new IllegalStateException(mod + " is not installed"));
    }
}
