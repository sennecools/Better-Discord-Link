package com.betterdiscordlink.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LuckPermsHookTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final Stubs.FakeLuckPerms luckPerms = new Stubs.FakeLuckPerms();
    private LuckPermsHook hook;

    @BeforeEach
    void setUp() {
        luckPerms.groups.add("donor");
        Stubs.LuckPermsProvider.instance = luckPerms;
        hook = LuckPermsHook.load(Stubs.LuckPermsProvider.classes());
        assertNotNull(hook);
    }

    @AfterEach
    void reset() {
        Stubs.LuckPermsProvider.instance = null;
    }

    @Test
    void absentModLoadsNothing() {
        assertNull(LuckPermsHook.load(Stubs.NONE));
    }

    @Test
    void addsGroupToOfflineUserThroughModifyUser() throws Exception {
        assertTrue(get(hook.change(STEVE, "donor", true)));
        assertEquals(List.of(STEVE), luckPerms.modified);
        assertEquals(Set.of(new Stubs.GroupNode("donor")), luckPerms.users.get(STEVE).nodes);
    }

    @Test
    void existingDirectGrantReportsUnchanged() throws Exception {
        get(hook.change(STEVE, "donor", true));
        assertFalse(get(hook.change(STEVE, "donor", true)));
    }

    @Test
    void removeReportsChangeThenAbsent() throws Exception {
        get(hook.change(STEVE, "donor", true));
        assertTrue(get(hook.change(STEVE, "donor", false)));
        assertFalse(get(hook.change(STEVE, "donor", false)));
    }

    @Test
    void unknownGroupFailsWithoutTouchingUser() {
        ExecutionException error = assertThrows(ExecutionException.class, () -> get(hook.change(STEVE, "ghost", true)));
        assertInstanceOf(IllegalArgumentException.class, error.getCause());
        assertTrue(luckPerms.modified.isEmpty());
    }

    @Test
    void unloadedApiFails() {
        Stubs.LuckPermsProvider.instance = null;
        ExecutionException error = assertThrows(ExecutionException.class, () -> get(hook.change(STEVE, "donor", true)));
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertNull(hook.primaryGroup(STEVE));
    }

    @Test
    void primaryGroupReadsLoadedUserOnly() {
        assertNull(hook.primaryGroup(STEVE));
        Stubs.FakeUser user = new Stubs.FakeUser();
        user.primary = "admin";
        luckPerms.users.put(STEVE, user);
        assertEquals("admin", hook.primaryGroup(STEVE));
    }

    private static boolean get(CompletableFuture<Boolean> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS);
    }
}
