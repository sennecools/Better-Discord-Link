package com.betterdiscordlink.transport.discord;

import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Hub-equivalent identity authority for standalone mode; confined to the transport's worker thread. */
final class LocalAuthority {
    static final long POOL_TTL_MS = 10 * 60_000L;
    static final long MAX_BIND_TTL_MS = 30 * 60_000L;
    static final int MAX_LIVE = 64;
    static final int MAX_ATTEMPTS = 5;
    static final long ATTEMPT_WINDOW_MS = 60_000L;
    static final String BAN_REASON = "Banned on Discord";

    enum Outcome { LINKED, INVALID, RATE_LIMITED, ALREADY_LINKED, BANNED, UNAVAILABLE }

    record Verification(Outcome outcome, UUID uuid, String name) {
    }

    private static final class Challenge {
        final String id;
        final String code;
        long expiresAt;
        UUID uuid;
        String username;

        Challenge(String id, String code, long expiresAt) {
            this.id = id;
            this.code = code;
            this.expiresAt = expiresAt;
        }
    }

    private final Supplier<IdentitySnapshot> state;
    private final BiConsumer<String, JsonObject> receive;
    private final LongSupplier clock;
    private final Random random;
    private final Map<String, Challenge> challenges = new LinkedHashMap<>();
    private final Map<String, ArrayDeque<Long>> attempts = new HashMap<>();

    LocalAuthority(Supplier<IdentitySnapshot> state, BiConsumer<String, JsonObject> receive, LongSupplier clock, Random random) {
        this.state = Objects.requireNonNull(state, "state");
        this.receive = Objects.requireNonNull(receive, "receive");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
    }

    long revision() {
        return Math.max(0, state.get().revision());
    }

    void announce() {
        JsonObject data = state.get().toJson();
        data.addProperty("revision", revision());
        data.addProperty("snapshotId", UUID.randomUUID().toString());
        data.addProperty("chunkIndex", 0);
        data.addProperty("chunkCount", 1);
        for (var element : data.getAsJsonArray("bans")) {
            element.getAsJsonObject().addProperty("reason", BAN_REASON);
        }
        receive.accept("state.snapshot", data);
    }

    void reserve(long count) {
        long now = clock.getAsLong();
        purge(now);
        long n = Math.max(0, Math.min(count, MAX_LIVE - challenges.size()));
        Set<String> codes = new HashSet<>();
        challenges.values().forEach(c -> codes.add(c.code));
        JsonArray out = new JsonArray();
        for (int i = 0; i < n; i++) {
            String code;
            do {
                code = String.format("%06d", random.nextInt(1_000_000));
            } while (!codes.add(code));
            Challenge challenge = new Challenge(UUID.randomUUID().toString(), code, now + POOL_TTL_MS);
            challenges.put(challenge.id, challenge);
            JsonObject entry = new JsonObject();
            entry.addProperty("challengeId", challenge.id);
            entry.addProperty("code", code);
            entry.addProperty("expiresAt", challenge.expiresAt);
            out.add(entry);
        }
        JsonObject data = new JsonObject();
        data.add("challenges", out);
        receive.accept("challenge.reserved", data);
    }

    boolean bind(String challengeId, UUID uuid, String username, long expiresAt) {
        long now = clock.getAsLong();
        purge(now);
        Challenge challenge = challengeId == null ? null : challenges.get(challengeId);
        if (challenge == null || uuid == null || username == null || challenge.uuid != null && !challenge.uuid.equals(uuid)) {
            return false;
        }
        challenges.values().removeIf(other -> other != challenge && uuid.equals(other.uuid));
        challenge.uuid = uuid;
        challenge.username = username;
        long requested = expiresAt > now ? expiresAt : challenge.expiresAt;
        challenge.expiresAt = Math.min(requested, now + MAX_BIND_TTL_MS);
        return true;
    }

    void cancel(String challengeId) {
        if (challengeId != null) {
            challenges.remove(challengeId);
        }
    }

    Verification verify(String discordId, String code, Collection<String> roles) {
        long now = clock.getAsLong();
        purge(now);
        if (!allowAttempt(discordId, now)) {
            return new Verification(Outcome.RATE_LIMITED, null, null);
        }
        byte[] given = code.getBytes(StandardCharsets.US_ASCII);
        Challenge match = null;
        for (Challenge challenge : challenges.values()) {
            boolean equal = MessageDigest.isEqual(challenge.code.getBytes(StandardCharsets.US_ASCII), given);
            if (equal && challenge.uuid != null && match == null) {
                match = challenge;
            }
        }
        if (match == null) {
            return new Verification(Outcome.INVALID, null, null);
        }
        IdentitySnapshot snapshot = state.get();
        if (snapshot.bans().contains(discordId)) {
            return new Verification(Outcome.BANNED, null, null);
        }
        for (IdentitySnapshot.Link link : snapshot.links().values()) {
            if (link.discordId().equals(discordId) && !link.uuid().equals(match.uuid)) {
                return new Verification(Outcome.ALREADY_LINKED, null, null);
            }
        }
        if (!link(match.uuid, discordId, match.username, roles)) {
            return new Verification(Outcome.UNAVAILABLE, null, null);
        }
        challenges.remove(match.id);
        attempts.remove(discordId);
        return new Verification(Outcome.LINKED, match.uuid, match.username);
    }

    /** Staff link that skips the code; refuses to move an existing link to a different account. */
    Verification assign(UUID uuid, String name, String discordId, Collection<String> roles) {
        IdentitySnapshot snapshot = state.get();
        if (snapshot.bans().contains(discordId)) {
            return new Verification(Outcome.BANNED, null, null);
        }
        IdentitySnapshot.Link existing = snapshot.links().get(uuid);
        if (existing != null && !existing.discordId().equals(discordId)) {
            return new Verification(Outcome.ALREADY_LINKED, null, null);
        }
        for (IdentitySnapshot.Link link : snapshot.links().values()) {
            if (link.discordId().equals(discordId) && !link.uuid().equals(uuid)) {
                return new Verification(Outcome.ALREADY_LINKED, null, null);
            }
        }
        if (!link(uuid, discordId, name, roles)) {
            return new Verification(Outcome.UNAVAILABLE, null, null);
        }
        challenges.values().removeIf(challenge -> uuid.equals(challenge.uuid));
        return new Verification(Outcome.LINKED, uuid, name);
    }

    /** Removes the matching links and returns them; Discord IDs that keep another link are still linked. */
    List<IdentitySnapshot.Link> unlink(Predicate<IdentitySnapshot.Link> match) {
        List<IdentitySnapshot.Link> removed = state.get().links().values().stream().filter(match).toList();
        for (IdentitySnapshot.Link link : removed) {
            JsonObject data = delta("link_remove");
            data.addProperty("uuid", link.uuid().toString());
            data.addProperty("discordId", link.discordId());
            receive.accept("state.delta", data);
        }
        return removed;
    }

    /** Returns true only when the bridge's snapshot shows the link after the synchronous receive. */
    boolean link(UUID uuid, String discordId, String name, Collection<String> roles) {
        JsonObject data = delta("link_upsert");
        data.addProperty("uuid", uuid.toString());
        data.addProperty("discordId", discordId);
        data.addProperty("lastName", name);
        data.add("roles", Json.array(new HashSet<>(roles)));
        data.addProperty("banned", state.get().bans().contains(discordId));
        receive.accept("state.delta", data);
        IdentitySnapshot after = state.get();
        IdentitySnapshot.Link link = after.links().get(uuid);
        return after.revision() == data.get("revision").getAsLong() && link != null && link.discordId().equals(discordId);
    }

    void roles(String discordId, Collection<String> roles) {
        Set<String> next = Set.copyOf(roles);
        for (UUID uuid : linkedUuids(discordId)) {
            IdentitySnapshot.Link link = state.get().links().get(uuid);
            if (link == null || link.roles().equals(next)) {
                continue;
            }
            JsonObject data = delta("roles_update");
            data.addProperty("uuid", uuid.toString());
            data.addProperty("discordId", discordId);
            data.add("roles", Json.array(next));
            receive.accept("state.delta", data);
        }
    }

    void ban(String discordId, boolean banned) {
        IdentitySnapshot snapshot = state.get();
        boolean current = snapshot.bans().contains(discordId)
                || snapshot.links().values().stream().anyMatch(l -> l.discordId().equals(discordId) && l.banned());
        if (current == banned || banned && linkedUuids(discordId).isEmpty()) {
            return;
        }
        JsonObject data = delta("ban_update");
        data.addProperty("discordId", discordId);
        data.addProperty("banned", banned);
        if (banned) {
            data.addProperty("reason", BAN_REASON);
        }
        receive.accept("state.delta", data);
    }

    Set<String> linkedDiscordIds() {
        Set<String> ids = new HashSet<>();
        state.get().links().values().forEach(link -> ids.add(link.discordId()));
        return ids;
    }

    private List<UUID> linkedUuids(String discordId) {
        return state.get().links().values().stream()
                .filter(link -> link.discordId().equals(discordId))
                .map(IdentitySnapshot.Link::uuid)
                .toList();
    }

    private JsonObject delta(String kind) {
        if (!state.get().initialized()) {
            announce();
        }
        long prev = revision();
        JsonObject data = new JsonObject();
        data.addProperty("revision", prev + 1);
        data.addProperty("prevRevision", prev);
        data.addProperty("kind", kind);
        return data;
    }

    private boolean allowAttempt(String discordId, long now) {
        ArrayDeque<Long> recent = attempts.computeIfAbsent(discordId, id -> new ArrayDeque<>());
        while (!recent.isEmpty() && recent.peekFirst() <= now - ATTEMPT_WINDOW_MS) {
            recent.pollFirst();
        }
        if (recent.size() >= MAX_ATTEMPTS) {
            return false;
        }
        recent.addLast(now);
        return true;
    }

    private void purge(long now) {
        challenges.values().removeIf(challenge -> challenge.expiresAt <= now);
        Iterator<ArrayDeque<Long>> it = attempts.values().iterator();
        while (it.hasNext()) {
            ArrayDeque<Long> recent = it.next();
            if (recent.isEmpty() || recent.peekLast() <= now - ATTEMPT_WINDOW_MS) {
                it.remove();
            }
        }
    }
}
