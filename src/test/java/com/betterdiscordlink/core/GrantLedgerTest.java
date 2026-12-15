package com.betterdiscordlink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GrantLedgerTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir
    Path dir;

    @Test
    void missingFileStartsEmpty() throws IOException {
        GrantLedger ledger = new GrantLedger(dir.resolve("grants.json"));
        assertTrue(ledger.owned().isEmpty());
        assertFalse(Files.exists(dir.resolve("grants.json")));
    }

    @Test
    void grantsSurviveReload() throws IOException {
        Path file = dir.resolve("nested/grants.json");
        GrantLedger ledger = new GrantLedger(file);
        ledger.add(PLAYER, "Steve", "ftbranks:vip");
        ledger.add(PLAYER, null, "luckperms:mod");

        GrantLedger reloaded = new GrantLedger(file);
        assertEquals(Map.of(PLAYER, Set.of("ftbranks:vip", "luckperms:mod")), reloaded.owned());
        assertEquals("Steve", reloaded.name(PLAYER));
        assertFalse(Files.exists(dir.resolve("nested/grants.json.tmp")));
    }

    @Test
    void removingLastGrantForgetsPlayer() throws IOException {
        Path file = dir.resolve("grants.json");
        GrantLedger ledger = new GrantLedger(file);
        ledger.add(PLAYER, "Steve", "ftbranks:vip");
        ledger.remove(PLAYER, "ftbranks:vip");
        ledger.remove(PLAYER, "ftbranks:never");

        assertTrue(new GrantLedger(file).owned().isEmpty());
        assertFalse(ledger.owns(PLAYER, "ftbranks:vip"));
    }

    @Test
    void corruptFileFailsLoudInsteadOfForgettingOwnership() throws IOException {
        Path file = dir.resolve("grants.json");
        Files.writeString(file, "{\"version\":1,\"players\":{\"not-a-uuid\":{}}}");
        assertThrows(IOException.class, () -> new GrantLedger(file));
        Files.writeString(file, "{garbage");
        assertThrows(IOException.class, () -> new GrantLedger(file));
    }

    @Test
    void failedWriteKeepsMemoryConsistentWithDisk() throws IOException {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "file, not a directory");
        GrantLedger ledger = new GrantLedger(blocker.resolve("grants.json"));
        assertThrows(IOException.class, () -> ledger.add(PLAYER, "Steve", "ftbranks:vip"));
        assertFalse(ledger.owns(PLAYER, "ftbranks:vip"));
    }
}
