package com.betterdiscordlink.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

public final class ChallengePool {
    static final long MIN_REMAINING_MS = 60_000L;
    static final long PENDING_TIMEOUT_MS = 30_000L;
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");

    private final BiPredicate<String, JsonObject> send;
    private final LongSupplier clock;
    private final Deque<Challenge> available = new ArrayDeque<>();
    private final Map<UUID, Challenge> bound = new HashMap<>();
    private final Map<String, Long> seen = new HashMap<>();
    private int desired;
    private int pending;
    private long pendingSince;
    private boolean reserving;

    public ChallengePool(BiPredicate<String, JsonObject> send) {
        this(send, System::currentTimeMillis);
    }

    public ChallengePool(BiPredicate<String, JsonObject> send, LongSupplier clock) {
        this.send = Objects.requireNonNull(send, "send");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public record Challenge(String challengeId, String code, long expiresAt) {
    }

    public synchronized String bind(UUID player, String username) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(username, "username");
        long now = clock.getAsLong();
        prune(now);
        Challenge current = bound.get(player);
        if (current != null) {
            if (current.expiresAt() - now >= MIN_REMAINING_MS) {
                return current.code();
            }
            bound.remove(player);
        }
        Challenge next = available.pollFirst();
        if (next == null) {
            topUp(now);
            return null;
        }
        JsonObject data = new JsonObject();
        data.addProperty("challengeId", next.challengeId());
        data.addProperty("uuid", player.toString());
        data.addProperty("username", username);
        data.addProperty("expiresAt", next.expiresAt());
        if (!send.test("challenge.bind", data)) {
            available.addFirst(next);
            return null;
        }
        bound.put(player, next);
        topUp(now);
        return next.code();
    }

    public synchronized void cancel(UUID player) {
        Challenge challenge = bound.remove(player);
        if (challenge == null || challenge.expiresAt() <= clock.getAsLong()) {
            return;
        }
        JsonObject data = new JsonObject();
        data.addProperty("challengeId", challenge.challengeId());
        send.test("challenge.cancel", data);
    }

    public synchronized void accept(JsonObject reservedData) {
        Objects.requireNonNull(reservedData, "reservedData");
        JsonElement array = reservedData.get("challenges");
        if (array == null || !array.isJsonArray()) {
            throw new IllegalArgumentException("challenges must be an array");
        }
        List<Challenge> parsed = new ArrayList<>();
        for (JsonElement element : (JsonArray) array) {
            parsed.add(parse(element));
        }
        long now = clock.getAsLong();
        prune(now);
        pending = Math.max(0, pending - parsed.size());
        for (Challenge challenge : parsed) {
            if (challenge.expiresAt() - now < MIN_REMAINING_MS || seen.containsKey(challenge.challengeId())) {
                continue;
            }
            seen.put(challenge.challengeId(), challenge.expiresAt());
            available.addLast(challenge);
        }
        topUp(now);
    }

    public synchronized void refill(int desired) {
        if (desired < 0) {
            throw new IllegalArgumentException("desired must be >= 0");
        }
        this.desired = desired;
        long now = clock.getAsLong();
        prune(now);
        topUp(now);
    }

    public synchronized void clear() {
        available.clear();
        bound.clear();
        pending = 0;
    }

    public synchronized int available() {
        prune(clock.getAsLong());
        return available.size();
    }

    private void topUp(long now) {
        if (reserving) {
            return;
        }
        if (pending > 0 && now - pendingSince >= PENDING_TIMEOUT_MS) {
            pending = 0;
        }
        int need = desired - available.size() - pending;
        if (need <= 0) {
            return;
        }
        JsonObject data = new JsonObject();
        data.addProperty("count", need);
        if (pending == 0) {
            pendingSince = now;
        }
        pending += need;
        reserving = true;
        boolean sent;
        try {
            sent = send.test("challenge.reserve", data);
        } catch (RuntimeException e) {
            pending = Math.max(0, pending - need);
            throw e;
        } finally {
            reserving = false;
        }
        if (!sent) {
            pending = Math.max(0, pending - need);
        }
    }

    private void prune(long now) {
        available.removeIf(challenge -> challenge.expiresAt() - now < MIN_REMAINING_MS);
        bound.values().removeIf(challenge -> challenge.expiresAt() <= now);
        seen.values().removeIf(expiresAt -> expiresAt <= now);
    }

    private static Challenge parse(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            throw new IllegalArgumentException("challenge must be an object");
        }
        JsonObject object = element.getAsJsonObject();
        String id = string(object, "challengeId");
        String code = string(object, "code");
        if (id.isBlank()) {
            throw new IllegalArgumentException("challengeId must not be blank");
        }
        if (!CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("code must be six digits");
        }
        JsonElement expires = object.get("expiresAt");
        if (expires == null || !expires.isJsonPrimitive() || !expires.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("expiresAt must be a number");
        }
        try {
            return new Challenge(id, code, expires.getAsBigDecimal().longValueExact());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("expiresAt must be an integer", e);
        }
    }

    private static String string(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(name + " must be a string");
        }
        return value.getAsString();
    }
}
