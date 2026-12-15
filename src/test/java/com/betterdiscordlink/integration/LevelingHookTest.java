package com.betterdiscordlink.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LevelingHookTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @AfterEach
    void reset() {
        Stubs.LevelingApi.VIEWS.clear();
        Stubs.LevelingApi.failure = null;
    }

    @Test
    void absentModLoadsNothing() {
        assertNull(LevelingHook.load(Stubs.NONE));
    }

    @Test
    void incompatibleApiLoadsNothing() {
        assertNull(LevelingHook.load(Stubs.classes(Map.of(
                LevelingHook.API, Object.class, LevelingHook.VIEW, Stubs.View.class))));
    }

    @Test
    void decoratesLevelAndStar() {
        Stubs.LevelingApi.VIEWS.put(STEVE, new Stubs.View(42, "★"));
        LevelingHook hook = LevelingHook.load(Stubs.LevelingApi.classes());
        assertNotNull(hook);

        JsonObject data = new JsonObject();
        hook.decorate(STEVE, data);

        assertEquals(42, data.get("level").getAsInt());
        assertEquals("★", data.get("starIcon").getAsString());
    }

    @Test
    void unknownPlayerAndFailuresLeaveDataUntouched() {
        LevelingHook hook = LevelingHook.load(Stubs.LevelingApi.classes());
        JsonObject data = new JsonObject();
        hook.decorate(STEVE, data);
        assertTrue(data.isEmpty());

        Stubs.LevelingApi.failure = new IllegalStateException("boom");
        hook.decorate(STEVE, data);
        hook.decorate(STEVE, data);
        assertTrue(data.isEmpty());
    }
}
