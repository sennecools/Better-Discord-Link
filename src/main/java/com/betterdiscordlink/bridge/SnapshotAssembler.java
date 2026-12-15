package com.betterdiscordlink.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class SnapshotAssembler {
    static final int MAX_CHUNKS = 512;
    static final int MAX_ID_LENGTH = 128;

    private String snapshotId;
    private long revision;
    private JsonObject[] chunks;
    private int received;
    private long startedAt;

    JsonObject accept(JsonObject data, long now) {
        String id = WireData.string(data, "snapshotId");
        if (id == null || id.isEmpty() || id.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException("snapshotId is missing or invalid");
        }
        long chunkRevision = WireData.requireLong(data, "revision");
        long count = WireData.requireLong(data, "chunkCount");
        long index = WireData.requireLong(data, "chunkIndex");
        if (chunkRevision < 0) {
            throw new IllegalArgumentException("revision must not be negative");
        }
        if (count < 1 || count > MAX_CHUNKS) {
            throw new IllegalArgumentException("chunkCount out of range");
        }
        if (index < 0 || index >= count) {
            throw new IllegalArgumentException("chunkIndex out of range");
        }
        array(data, "links");
        array(data, "bans");
        if (!id.equals(snapshotId)) {
            snapshotId = id;
            revision = chunkRevision;
            chunks = new JsonObject[(int) count];
            received = 0;
            startedAt = now;
        } else if (revision != chunkRevision || chunks.length != count) {
            reset();
            throw new IllegalArgumentException("chunk metadata does not match its snapshot");
        }
        if (chunks[(int) index] != null) {
            return null;
        }
        chunks[(int) index] = data;
        received++;
        if (received < chunks.length) {
            return null;
        }
        JsonArray links = new JsonArray();
        JsonArray bans = new JsonArray();
        for (JsonObject chunk : chunks) {
            links.addAll(array(chunk, "links"));
            bans.addAll(array(chunk, "bans"));
        }
        JsonObject merged = new JsonObject();
        merged.addProperty("snapshotId", snapshotId);
        merged.addProperty("revision", revision);
        merged.addProperty("chunkIndex", 0);
        merged.addProperty("chunkCount", 1);
        merged.add("links", links);
        merged.add("bans", bans);
        reset();
        return merged;
    }

    boolean active() {
        return snapshotId != null;
    }

    long startedAt() {
        return startedAt;
    }

    void reset() {
        snapshotId = null;
        chunks = null;
        received = 0;
        revision = 0;
        startedAt = 0;
    }

    private static JsonArray array(JsonObject data, String key) {
        JsonElement element = data.get(key);
        if (element == null || element.isJsonNull()) {
            return new JsonArray();
        }
        if (!element.isJsonArray()) {
            throw new IllegalArgumentException(key + " must be an array");
        }
        return element.getAsJsonArray();
    }
}
