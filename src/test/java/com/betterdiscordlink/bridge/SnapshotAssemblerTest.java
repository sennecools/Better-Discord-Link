package com.betterdiscordlink.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotAssemblerTest {
    private final SnapshotAssembler assembler = new SnapshotAssembler();

    @Test
    void singleChunkCompletesImmediately() {
        JsonObject merged = assembler.accept(chunk("s1", 5, 0, 1, "a"), 0);
        assertNotNull(merged);
        assertEquals(5, merged.get("revision").getAsLong());
        assertEquals(1, merged.getAsJsonArray("links").size());
        assertFalse(assembler.active());
    }

    @Test
    void mergesOutOfOrderChunksAndIgnoresDuplicates() {
        assertNull(assembler.accept(chunk("s1", 7, 2, 3, "c"), 0));
        assertNull(assembler.accept(chunk("s1", 7, 0, 3, "a"), 0));
        assertNull(assembler.accept(chunk("s1", 7, 0, 3, "a"), 0));
        assertTrue(assembler.active());
        JsonObject merged = assembler.accept(chunk("s1", 7, 1, 3, "b"), 0);
        assertNotNull(merged);
        JsonArray links = merged.getAsJsonArray("links");
        assertEquals(3, links.size());
        assertEquals("a", links.get(0).getAsJsonObject().get("marker").getAsString());
        assertEquals("b", links.get(1).getAsJsonObject().get("marker").getAsString());
        assertEquals("c", links.get(2).getAsJsonObject().get("marker").getAsString());
    }

    @Test
    void mismatchedMetadataDiscardsAssembly() {
        assembler.accept(chunk("s1", 7, 0, 2, "a"), 0);
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("s1", 8, 1, 2, "b"), 0));
        assertFalse(assembler.active());
        assembler.accept(chunk("s1", 7, 0, 2, "a"), 0);
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("s1", 7, 1, 3, "b"), 0));
        assertFalse(assembler.active());
    }

    @Test
    void newSnapshotIdReplacesPartialOne() {
        assembler.accept(chunk("s1", 7, 0, 2, "a"), 0);
        assertNotNull(assembler.accept(chunk("s2", 9, 0, 1, "z"), 0));
        assertFalse(assembler.active());
    }

    @Test
    void rejectsInvalidChunks() {
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("s", 1, 1, 1, "a"), 0));
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("s", 1, 0, 0, "a"), 0));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(chunk("s", 1, 0, SnapshotAssembler.MAX_CHUNKS + 1, "a"), 0));
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("s", -1, 0, 1, "a"), 0));
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(chunk("", 1, 0, 1, "a"), 0));
        JsonObject badLinks = chunk("s", 1, 0, 1, "a");
        badLinks.addProperty("links", "nope");
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(badLinks, 0));
        JsonObject fractional = chunk("s", 1, 0, 1, "a");
        fractional.addProperty("chunkIndex", 0.5);
        assertThrows(IllegalArgumentException.class, () -> assembler.accept(fractional, 0));
    }

    private static JsonObject chunk(String id, long revision, long index, long count, String marker) {
        JsonObject data = new JsonObject();
        data.addProperty("snapshotId", id);
        data.addProperty("revision", revision);
        data.addProperty("chunkIndex", index);
        data.addProperty("chunkCount", count);
        JsonArray links = new JsonArray();
        JsonObject link = new JsonObject();
        link.addProperty("marker", marker);
        links.add(link);
        data.add("links", links);
        data.add("bans", new JsonArray());
        return data;
    }
}
