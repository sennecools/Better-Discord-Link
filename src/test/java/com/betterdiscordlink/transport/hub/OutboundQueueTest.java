package com.betterdiscordlink.transport.hub;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboundQueueTest {
    private static final long NOW = 1_000_000L;

    private static OutboundQueue.Item item(String type, String id) {
        return OutboundQueue.item(type, id, new JsonObject(), NOW);
    }

    private static OutboundQueue.Item event(String event, String id) {
        JsonObject data = new JsonObject();
        data.addProperty("event", event);
        return OutboundQueue.item("server.event", id, data, NOW);
    }

    @Test
    void pollsHighBeforeNormalBeforeLowInFifoOrder() {
        OutboundQueue queue = new OutboundQueue();
        assertTrue(queue.offer(item("console.batch", "low"), NOW));
        assertTrue(queue.offer(item("chat.minecraft", "normal1"), NOW));
        assertTrue(queue.offer(item("sync.result", "high"), NOW));
        assertTrue(queue.offer(item("chat.minecraft", "normal2"), NOW));

        assertEquals("high", queue.poll(NOW).id());
        assertEquals("normal1", queue.poll(NOW).id());
        assertEquals("normal2", queue.poll(NOW).id());
        assertEquals("low", queue.poll(NOW).id());
        assertNull(queue.poll(NOW));
    }

    @Test
    void expiredItemsAreDroppedOnPoll() {
        OutboundQueue queue = new OutboundQueue();
        queue.offer(item("chat.minecraft", "chat"), NOW);
        assertNull(queue.poll(NOW + 31_000));
        assertEquals(1, queue.dropped());
    }

    @Test
    void lanesAreBounded() {
        OutboundQueue queue = new OutboundQueue(1, 2, 1);
        assertTrue(queue.offer(item("chat.minecraft", "a"), NOW));
        assertTrue(queue.offer(item("chat.minecraft", "b"), NOW));
        assertFalse(queue.offer(item("chat.minecraft", "c"), NOW));
        assertTrue(queue.offer(item("sync.result", "d"), NOW));
        assertEquals(3, queue.size());
    }

    @Test
    void statusIsCoalescedToTheLatest() {
        OutboundQueue queue = new OutboundQueue();
        queue.offer(item("server.status", "old"), NOW);
        queue.offer(item("server.status", "new"), NOW);
        assertEquals(1, queue.size());
        assertEquals("new", queue.poll(NOW).id());
    }

    @Test
    void lifecycleEventsAreHighPriorityAndNeverExpire() {
        OutboundQueue queue = new OutboundQueue(4, 1, 1);
        assertTrue(queue.offer(item("chat.minecraft", "chat"), NOW));
        assertTrue(queue.offer(event("starting", "starting"), NOW));
        assertTrue(queue.offer(event("started", "started"), NOW));
        assertFalse(queue.offer(event("join", "join"), NOW));

        long hoursLater = NOW + 6 * 3_600_000L;
        assertEquals("starting", queue.poll(hoursLater).id());
        assertEquals("started", queue.poll(hoursLater).id());
        assertNull(queue.poll(hoursLater));
    }

    @Test
    void bindExpiresWithTheChallenge() {
        JsonObject data = new JsonObject();
        data.addProperty("expiresAt", NOW + 5);
        OutboundQueue.Item bind = OutboundQueue.item("challenge.bind", "bind", data, NOW);
        assertEquals(NOW + 5, bind.expiresAt());
        assertFalse(new OutboundQueue().offer(bind, NOW + 5));
    }

    @Test
    void connectionLostRequeuesUnackedAheadAndDropsSessionScoped() {
        OutboundQueue queue = new OutboundQueue();
        queue.offer(item("state.resync", "resync"), NOW);
        queue.offer(item("chat.minecraft", "c1"), NOW);
        queue.offer(item("chat.minecraft", "c2"), NOW);
        OutboundQueue.Item resync = queue.poll(NOW);
        queue.sent(resync);
        OutboundQueue.Item c1 = queue.poll(NOW);
        assertEquals("c1", c1.id());
        queue.sent(c1);
        queue.offer(item("challenge.reserve", "reserve"), NOW);
        queue.offer(item("chat.minecraft", "c3"), NOW);

        queue.connectionLost(NOW);

        assertEquals(0, queue.unackedSize());
        assertEquals("c1", queue.poll(NOW).id());
        assertEquals("c2", queue.poll(NOW).id());
        assertEquals("c3", queue.poll(NOW).id());
        assertNull(queue.poll(NOW));
    }

    @Test
    void connectionLostDropsExpiredUnacked() {
        OutboundQueue queue = new OutboundQueue();
        queue.offer(item("chat.minecraft", "c1"), NOW);
        queue.sent(queue.poll(NOW));
        queue.connectionLost(NOW + 60_000);
        assertNull(queue.poll(NOW + 60_000));
    }

    @Test
    void settledItemsAreNotRequeued() {
        OutboundQueue queue = new OutboundQueue();
        queue.offer(item("sync.result", "s1"), NOW);
        queue.offer(item("sync.result", "s2"), NOW);
        OutboundQueue.Item first = queue.poll(NOW);
        OutboundQueue.Item second = queue.poll(NOW);
        queue.sent(first);
        queue.sent(second);
        assertTrue(queue.settle("s1"));
        assertFalse(queue.settle("s1"));

        queue.connectionLost(NOW);

        assertEquals("s2", queue.poll(NOW).id());
        assertNull(queue.poll(NOW));
    }

    @Test
    void unknownTypesHaveNoPolicy() {
        assertNull(OutboundQueue.policy("chat.discord"));
        assertNull(OutboundQueue.policy("hello"));
        assertThrows(IllegalArgumentException.class, () -> item("welcome", "x"));
    }
}
