package com.betterdiscordlink.mixin;

import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

public final class PrivateDenials<T> {
    private record Entry<T>(T replacement, long expiresAt) {
    }

    private final Map<T, Entry<T>> entries = new IdentityHashMap<>();
    private final LongSupplier nanoClock;
    private final long ttlNanos;

    public PrivateDenials(LongSupplier nanoClock, Duration ttl) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.ttlNanos = ttl.toNanos();
    }

    public synchronized void put(T shown, T replacement) {
        Objects.requireNonNull(shown, "shown");
        Objects.requireNonNull(replacement, "replacement");
        long now = nanoClock.getAsLong();
        prune(now);
        entries.put(shown, new Entry<>(replacement, now + ttlNanos));
    }

    public synchronized T take(T outgoing) {
        Entry<T> entry = entries.remove(outgoing);
        if (entry == null || nanoClock.getAsLong() - entry.expiresAt() > 0) {
            return outgoing;
        }
        return entry.replacement();
    }

    public synchronized int size() {
        return entries.size();
    }

    private void prune(long now) {
        Iterator<Entry<T>> iterator = entries.values().iterator();
        while (iterator.hasNext()) {
            if (now - iterator.next().expiresAt() > 0) {
                iterator.remove();
            }
        }
    }
}
