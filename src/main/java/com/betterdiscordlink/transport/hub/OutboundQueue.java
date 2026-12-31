package com.betterdiscordlink.transport.hub;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Not thread-safe: HubTransport guards every call with its lock. */
final class OutboundQueue {
    enum Lane { HIGH, NORMAL, LOW }

    record Policy(Lane lane, long ttlMillis, boolean sessionScoped, boolean coalesce) {
    }

    record Item(String type, String id, JsonObject data, long expiresAt, boolean sessionScoped, Lane lane) {
    }

    static final int MAX_UNACKED = 1024;

    static final Set<String> LIFECYCLE_EVENTS = Set.of("starting", "started", "stopping", "stopped");

    private static final long SECOND = 1000L;
    private static final long MINUTE = 60 * SECOND;
    private static final Map<String, Policy> POLICIES = Map.ofEntries(
            Map.entry("state.resync", new Policy(Lane.HIGH, 30 * SECOND, true, false)),
            Map.entry("challenge.reserve", new Policy(Lane.HIGH, 30 * SECOND, true, false)),
            Map.entry("challenge.bind", new Policy(Lane.HIGH, 5 * MINUTE, false, false)),
            Map.entry("challenge.cancel", new Policy(Lane.HIGH, 5 * MINUTE, false, false)),
            Map.entry("sync.result", new Policy(Lane.HIGH, 10 * MINUTE, false, false)),
            Map.entry("server.event", new Policy(Lane.NORMAL, 5 * MINUTE, false, false)),
            Map.entry("chat.minecraft", new Policy(Lane.NORMAL, 30 * SECOND, false, false)),
            Map.entry("chat.website", new Policy(Lane.NORMAL, 5 * SECOND, true, false)),
            Map.entry("server.status", new Policy(Lane.LOW, MINUTE, false, true)),
            Map.entry("player.profile", new Policy(Lane.LOW, MINUTE, false, false)),
            Map.entry("server.command.result", new Policy(Lane.NORMAL, 5 * MINUTE, false, false)),
            Map.entry("console.batch", new Policy(Lane.LOW, MINUTE, false, false)));

    private final Map<Lane, ArrayDeque<Item>> lanes = new EnumMap<>(Lane.class);
    private final Map<Lane, Integer> capacities = new EnumMap<>(Lane.class);
    private final LinkedHashMap<String, Item> unacked = new LinkedHashMap<>();
    private long dropped;

    OutboundQueue(int high, int normal, int low) {
        capacities.put(Lane.HIGH, high);
        capacities.put(Lane.NORMAL, normal);
        capacities.put(Lane.LOW, low);
        for (Lane lane : Lane.values()) {
            lanes.put(lane, new ArrayDeque<>());
        }
    }

    OutboundQueue() {
        this(256, 512, 32);
    }

    static Policy policy(String type) {
        return POLICIES.get(type);
    }

    static Item item(String type, String id, JsonObject data, long now) {
        Policy policy = POLICIES.get(type);
        if (policy == null) {
            throw new IllegalArgumentException("not an outbound application type: " + type);
        }
        long expiresAt = now + policy.ttlMillis();
        Lane lane = policy.lane();
        if ("challenge.bind".equals(type) && data.get("expiresAt") instanceof JsonPrimitive p && p.isNumber()) {
            expiresAt = p.getAsLong();
        }
        if ("server.event".equals(type) && data.get("event") instanceof JsonPrimitive p && p.isString()
                && LIFECYCLE_EVENTS.contains(p.getAsString())) {
            expiresAt = Long.MAX_VALUE;
            lane = Lane.HIGH;
        }
        return new Item(type, id, data, expiresAt, policy.sessionScoped(), lane);
    }

    boolean offer(Item item, long now) {
        Policy policy = POLICIES.get(item.type());
        if (policy == null || item.expiresAt() <= now) {
            return false;
        }
        ArrayDeque<Item> lane = lanes.get(item.lane());
        purgeExpired(lane, now);
        if (policy.coalesce()) {
            lane.removeIf(queued -> queued.type().equals(item.type()));
        }
        if (lane.size() >= capacities.get(item.lane())) {
            dropped++;
            return false;
        }
        lane.addLast(item);
        return true;
    }

    Item poll(long now) {
        for (Lane lane : Lane.values()) {
            ArrayDeque<Item> queue = lanes.get(lane);
            purgeExpired(queue, now);
            Item item = queue.pollFirst();
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    void sent(Item item) {
        if (unacked.size() >= MAX_UNACKED) {
            Iterator<String> oldest = unacked.keySet().iterator();
            oldest.next();
            oldest.remove();
            dropped++;
        }
        unacked.put(item.id(), item);
    }

    boolean settle(String id) {
        return unacked.remove(id) != null;
    }

    void discard(String type, String id) {
        lanes.get(POLICIES.get(type).lane()).removeIf(item -> item.id().equals(id));
    }

    /** Requeues unacknowledged frames ahead of newer ones and drops everything bound to the lost session. */
    void connectionLost(long now) {
        Map<Lane, List<Item>> retry = new EnumMap<>(Lane.class);
        for (Item item : unacked.values()) {
            if (!item.sessionScoped() && item.expiresAt() > now) {
                retry.computeIfAbsent(item.lane(), lane -> new ArrayList<>()).add(item);
            } else {
                dropped++;
            }
        }
        unacked.clear();
        for (Lane lane : Lane.values()) {
            ArrayDeque<Item> queue = lanes.get(lane);
            int before = queue.size();
            queue.removeIf(Item::sessionScoped);
            dropped += before - queue.size();
            List<Item> items = retry.getOrDefault(lane, List.of());
            for (int i = items.size() - 1; i >= 0; i--) {
                Item item = items.get(i);
                if (POLICIES.get(item.type()).coalesce() && queue.stream().anyMatch(q -> q.type().equals(item.type()))) {
                    continue;
                }
                queue.addFirst(item);
            }
            int capacity = capacities.get(lane);
            while (queue.size() > capacity) {
                queue.pollFirst();
                dropped++;
            }
        }
    }

    int size() {
        return lanes.values().stream().mapToInt(ArrayDeque::size).sum();
    }

    int unackedSize() {
        return unacked.size();
    }

    long dropped() {
        return dropped;
    }

    private void purgeExpired(ArrayDeque<Item> queue, long now) {
        int before = queue.size();
        queue.removeIf(item -> item.expiresAt() <= now);
        dropped += before - queue.size();
    }
}
