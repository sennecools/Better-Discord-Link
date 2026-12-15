package com.betterdiscordlink.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChallengePoolTest {
    record Sent(String type, JsonObject data) {
    }

    final List<Sent> sent = new ArrayList<>();
    final AtomicBoolean online = new AtomicBoolean(true);
    final AtomicLong now = new AtomicLong(1_000_000L);
    final ChallengePool pool = new ChallengePool((type, data) -> {
        if (!online.get()) {
            return false;
        }
        sent.add(new Sent(type, data));
        return true;
    }, now::get);

    static JsonObject reserved(String... idCodeExpiry) {
        StringBuilder out = new StringBuilder("{\"challenges\":[");
        for (int i = 0; i < idCodeExpiry.length; i += 3) {
            if (i > 0) {
                out.append(',');
            }
            out.append("{\"challengeId\":\"%s\",\"code\":\"%s\",\"expiresAt\":%s}"
                    .formatted(idCodeExpiry[i], idCodeExpiry[i + 1], idCodeExpiry[i + 2]));
        }
        return JsonParser.parseString(out.append("]}").toString()).getAsJsonObject();
    }

    String later() {
        return Long.toString(now.get() + 300_000L);
    }

    @Test
    void refillRequestsOnlyWhatIsMissing() {
        pool.refill(3);
        assertEquals("challenge.reserve", sent.get(0).type());
        assertEquals(3, sent.get(0).data().get("count").getAsInt());
        pool.refill(3);
        assertEquals(1, sent.size());
        pool.accept(reserved("a", "111111", later(), "b", "222222", later(), "c", "333333", later()));
        assertEquals(3, pool.available());
        assertEquals(1, sent.size());
    }

    @Test
    void synchronousReserveReplyDoesNotLeaveStalePending() {
        List<Integer> requests = new ArrayList<>();
        ChallengePool[] holder = new ChallengePool[1];
        holder[0] = new ChallengePool((type, data) -> {
            if (type.equals("challenge.reserve")) {
                int count = data.get("count").getAsInt();
                requests.add(count);
                String[] reply = new String[count * 3];
                for (int i = 0; i < count; i++) {
                    String id = "r" + requests.size() + "-" + i;
                    reply[i * 3] = id;
                    reply[i * 3 + 1] = String.format("%06d", requests.size() * 10 + i);
                    reply[i * 3 + 2] = later();
                }
                holder[0].accept(reserved(reply));
            }
            return true;
        }, now::get);
        ChallengePool inline = holder[0];
        inline.refill(3);
        assertEquals(List.of(3), requests);
        assertEquals(3, inline.available());
        inline.bind(UUID.randomUUID(), "Steve");
        assertEquals(List.of(3, 1), requests);
        assertEquals(3, inline.available());
        inline.refill(3);
        assertEquals(List.of(3, 1), requests);
    }

    @Test
    void failedReserveSendIsRolledBack() {
        online.set(false);
        pool.refill(2);
        online.set(true);
        pool.refill(2);
        assertEquals(1, sent.size());
        assertEquals(2, sent.get(0).data().get("count").getAsInt());
    }

    @Test
    void pendingRequestTimesOut() {
        pool.refill(2);
        now.addAndGet(ChallengePool.PENDING_TIMEOUT_MS);
        pool.refill(2);
        assertEquals(2, sent.size());
    }

    @Test
    void bindIsIdempotentAndBindsOnce() {
        pool.accept(reserved("a", "111111", later(), "b", "222222", later()));
        UUID steve = UUID.randomUUID();
        UUID alex = UUID.randomUUID();
        assertEquals("111111", pool.bind(steve, "Steve"));
        Sent bind = sent.get(0);
        assertEquals("challenge.bind", bind.type());
        assertEquals("a", bind.data().get("challengeId").getAsString());
        assertEquals(steve.toString(), bind.data().get("uuid").getAsString());
        assertEquals("Steve", bind.data().get("username").getAsString());
        assertEquals("111111", pool.bind(steve, "Steve"));
        assertEquals(1, sent.size());
        assertEquals("222222", pool.bind(alex, "Alex"));
        assertNull(pool.bind(UUID.randomUUID(), "Other"));
    }

    @Test
    void duplicateReservationsAreIgnoredEvenAfterBinding() {
        pool.accept(reserved("a", "111111", later()));
        pool.bind(UUID.randomUUID(), "Steve");
        pool.accept(reserved("a", "111111", later(), "a", "111111", later()));
        assertEquals(0, pool.available());
    }

    @Test
    void expiredBindingIsReplaced() {
        pool.accept(reserved("a", "111111", later(), "b", "222222", Long.toString(now.get() + 600_000L)));
        UUID steve = UUID.randomUUID();
        assertEquals("111111", pool.bind(steve, "Steve"));
        now.addAndGet(300_000L - ChallengePool.MIN_REMAINING_MS + 1);
        assertEquals("222222", pool.bind(steve, "Steve"));
    }

    @Test
    void nearlyExpiredReservationsAreSkipped() {
        pool.accept(reserved("a", "111111", Long.toString(now.get() + 1_000L), "b", "222222", later()));
        assertEquals(1, pool.available());
        assertEquals("222222", pool.bind(UUID.randomUUID(), "Steve"));
    }

    @Test
    void failedBindSendKeepsChallenge() {
        pool.accept(reserved("a", "111111", later()));
        online.set(false);
        assertNull(pool.bind(UUID.randomUUID(), "Steve"));
        online.set(true);
        assertEquals(1, pool.available());
        assertEquals("111111", pool.bind(UUID.randomUUID(), "Steve"));
    }

    @Test
    void bindTopsUpToDesired() {
        pool.refill(1);
        pool.accept(reserved("a", "111111", later()));
        sent.clear();
        pool.bind(UUID.randomUUID(), "Steve");
        assertEquals(List.of("challenge.bind", "challenge.reserve"), sent.stream().map(Sent::type).toList());
    }

    @Test
    void cancelSendsCancelAndFreesPlayer() {
        pool.accept(reserved("a", "111111", later(), "b", "222222", later()));
        UUID steve = UUID.randomUUID();
        pool.bind(steve, "Steve");
        pool.cancel(steve);
        Sent cancel = sent.get(sent.size() - 1);
        assertEquals("challenge.cancel", cancel.type());
        assertEquals("a", cancel.data().get("challengeId").getAsString());
        int count = sent.size();
        pool.cancel(steve);
        assertEquals(count, sent.size());
        assertNotEquals("111111", pool.bind(steve, "Steve"));
    }

    @Test
    void clearDropsEverything() {
        pool.accept(reserved("a", "111111", later()));
        pool.clear();
        assertEquals(0, pool.available());
        pool.accept(reserved("a", "111111", later()));
        assertEquals(0, pool.available());
    }

    @Test
    void rejectsMalformedReservations() {
        assertThrows(IllegalArgumentException.class, () -> pool.accept(new JsonObject()));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(reserved("a", "12345", later())));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(reserved("a", "abcdef", later())));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(reserved(" ", "123456", later())));
        assertThrows(IllegalArgumentException.class, () -> pool.accept(reserved("a", "123456", "1.5")));
        assertTrue(pool.available() == 0);
    }
}
