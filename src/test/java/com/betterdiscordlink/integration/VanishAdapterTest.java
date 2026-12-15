package com.betterdiscordlink.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VanishAdapterTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @AfterEach
    void reset() {
        Stubs.VanishApi.VANISHED.clear();
    }

    @Test
    void configuredHiddenPlayersAreAlwaysHidden() {
        VanishAdapter vanish = VanishAdapter.load(Stubs.NONE, List.of(STEVE.toString()));
        assertTrue(vanish.hidden(STEVE, null));
        assertFalse(vanish.hidden(ALEX, "alex"));
    }

    @Test
    void asksInstalledVanishModAndToleratesFailures() {
        Stubs.VanishApi.VANISHED.add("steve");
        VanishAdapter vanish = VanishAdapter.load(Stubs.classes(Map.of(
                "me.drex.vanish.api.VanishAPI", Stubs.VanishApi.class)), List.of());
        assertTrue(vanish.hidden(STEVE, "steve"));
        assertFalse(vanish.hidden(ALEX, "alex"));
        assertFalse(vanish.hidden(ALEX, "boom"));
        assertFalse(vanish.hidden(ALEX, null));
    }

    @Test
    void incompatibleVanishApiIsIgnored() {
        VanishAdapter vanish = VanishAdapter.load(Stubs.classes(Map.of(
                "redstonedubstep.mods.vanishmod.VanishUtil", Object.class)), List.of());
        assertFalse(vanish.hidden(STEVE, "steve"));
    }

    @Test
    void malformedHiddenPlayerIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> VanishAdapter.load(Stubs.NONE, List.of("nope")));
    }
}
