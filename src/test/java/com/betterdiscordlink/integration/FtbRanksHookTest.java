package com.betterdiscordlink.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FtbRanksHookTest {
    private static final GameProfile STEVE =
            new GameProfile(UUID.fromString("00000000-0000-0000-0000-000000000001"), "Steve");

    private final Stubs.FakeRankManager manager = new Stubs.FakeRankManager();
    private final Stubs.FakeRank vip = new Stubs.FakeRank("VIP");
    private FtbRanksHook hook;

    @BeforeEach
    void setUp() {
        manager.ranks.put("vip", vip);
        Stubs.RanksApi.manager = manager;
        hook = FtbRanksHook.load(Stubs.RanksApi.classes());
        assertNotNull(hook);
    }

    @AfterEach
    void reset() {
        Stubs.RanksApi.manager = null;
    }

    @Test
    void absentModLoadsNothing() {
        assertNull(FtbRanksHook.load(Stubs.NONE));
    }

    @Test
    void addReportsChangeThenAlreadyPresent() {
        assertTrue(hook.change(STEVE, "vip", true));
        assertFalse(hook.change(STEVE, "vip", true));
        assertTrue(vip.members.contains(STEVE));
    }

    @Test
    void removeReportsChangeThenAlreadyAbsent() {
        hook.change(STEVE, "vip", true);
        assertTrue(hook.change(STEVE, "vip", false));
        assertFalse(hook.change(STEVE, "vip", false));
    }

    @Test
    void unknownRankFails() {
        IllegalArgumentException error =
                assertThrows(IllegalArgumentException.class, () -> hook.change(STEVE, "ghost", true));
        assertEquals("Unknown FTB Ranks rank ghost", error.getMessage());
    }

    @Test
    void uninitializedManagerFails() {
        Stubs.RanksApi.manager = null;
        assertThrows(IllegalStateException.class, () -> hook.change(STEVE, "vip", true));
        assertNull(hook.rank(null));
    }

    @Test
    void rankNameIsFirstPlayerRank() {
        assertNull(hook.rank(null));
        manager.playerRanks.add(vip);
        manager.playerRanks.add(new Stubs.FakeRank("Member"));
        assertEquals("VIP", hook.rank(null));
    }
}
