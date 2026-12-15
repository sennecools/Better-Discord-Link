package com.betterdiscordlink.storage;

import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateStoreTest {
    @TempDir
    Path dir;

    static IdentitySnapshot sample() {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        return new IdentitySnapshot(7,
                Map.of(uuid, new IdentitySnapshot.Link(uuid, "123", "Näme \"<q>\"", Set.of("a", "b"), false)),
                Set.of("456"));
    }

    @Test
    void missingFileIsUninitialized() {
        assertFalse(new StateStore(dir.resolve("state.json")).load().initialized());
    }

    @Test
    void roundTrips() throws IOException {
        StateStore store = new StateStore(dir.resolve("nested/state.json"));
        store.save(sample());
        assertEquals(sample(), store.load());
        IdentitySnapshot empty = new IdentitySnapshot(0, Map.of(), Set.of());
        store.save(empty);
        assertEquals(empty, store.load());
        try (var files = Files.list(dir.resolve("nested"))) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void refusesUninitialized() {
        assertThrows(IllegalArgumentException.class, () -> new StateStore(dir.resolve("s.json")).save(IdentitySnapshot.empty()));
    }

    @Test
    void tamperedFileFailsClosedAndIsQuarantined() throws IOException {
        Path file = dir.resolve("state.json");
        StateStore store = new StateStore(file);
        store.save(sample());
        Files.writeString(file, Files.readString(file).replace("\"123\"", "\"124\""), StandardCharsets.UTF_8);
        assertFalse(store.load().initialized());
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(dir.resolve("state.json.corrupt")));
    }

    @Test
    void truncatedOrWrongFormatFailsClosed() throws IOException {
        Path file = dir.resolve("state.json");
        StateStore store = new StateStore(file);
        Files.writeString(file, "{\"format\":1,\"sha256\":\"", StandardCharsets.UTF_8);
        assertFalse(store.load().initialized());
        store.save(sample());
        String text = Files.readString(file);
        Files.writeString(file, text.replace("\"format\":1", "\"format\":2"), StandardCharsets.UTF_8);
        assertFalse(store.load().initialized());
    }

    @Test
    void fileIsVersionedJson() throws IOException {
        Path file = dir.resolve("state.json");
        new StateStore(file).save(sample());
        var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(1, root.get("format").getAsInt());
        assertEquals(64, root.get("sha256").getAsString().length());
        assertEquals(7, root.getAsJsonObject("snapshot").get("revision").getAsLong());
    }
}
