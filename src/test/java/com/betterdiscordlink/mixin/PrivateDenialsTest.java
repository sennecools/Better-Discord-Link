package com.betterdiscordlink.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PrivateDenialsTest {
    private final AtomicLong clock = new AtomicLong();
    private final PrivateDenials<String> denials = new PrivateDenials<>(clock::get, Duration.ofSeconds(30));

    @Test
    void replacesOnlyTheExactRegisteredInstanceOnce() {
        String shown = new String("Verify on Discord");
        denials.put(shown, "Verify on Discord, code 123456");

        String equalButDistinct = new String("Verify on Discord");
        assertSame(equalButDistinct, denials.take(equalButDistinct));
        assertEquals("Verify on Discord, code 123456", denials.take(shown));
        assertSame(shown, denials.take(shown));
        assertEquals(0, denials.size());
    }

    @Test
    void unknownOutgoingReasonPassesThroughUnchanged() {
        String vanilla = new String("You are banned");
        assertSame(vanilla, denials.take(vanilla));
    }

    @Test
    void expiredEntryIsNotUsedAndIsPrunedOnNextPut() {
        String stale = new String("stale");
        denials.put(stale, "stale-private");
        clock.addAndGet(Duration.ofSeconds(31).toNanos());
        assertSame(stale, denials.take(stale));

        String old = new String("old");
        denials.put(old, "old-private");
        clock.addAndGet(Duration.ofSeconds(31).toNanos());
        denials.put(new String("fresh"), "fresh-private");
        assertEquals(1, denials.size());
        assertSame(old, denials.take(old));
    }

    @Test
    void entryWithinTtlIsUsed() {
        String shown = new String("shown");
        denials.put(shown, "private");
        clock.addAndGet(Duration.ofSeconds(30).toNanos());
        assertEquals("private", denials.take(shown));
    }

    @Test
    void rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class, () -> new PrivateDenials<String>(clock::get, Duration.ZERO));
    }
}
