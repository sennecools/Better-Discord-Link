package com.betterdiscordlink.minecraft.events;

import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventRelayTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static DisplayInfo display(boolean announceChat, boolean hidden) {
        return new DisplayInfo(null, null, null, Optional.empty(), AdvancementType.TASK, true, announceChat, hidden);
    }

    @Test
    void visibleAdvancementIsRelayed() {
        assertTrue(EventRelay.shouldRelayAdvancement("pack:goals/first_steps", display(true, false), true, true));
    }

    @Test
    void hiddenDisplayIsExcludedWhenOptedIn() {
        assertFalse(EventRelay.shouldRelayAdvancement("pack:goals/hidden", display(true, true), true, true));
        assertTrue(EventRelay.shouldRelayAdvancement("pack:goals/hidden", display(true, true), true, false));
    }

    @Test
    void recipeAdvancementIsExcludedWhenOptedIn() {
        assertFalse(EventRelay.shouldRelayAdvancement("pack:recipes/misc/atm_star", display(true, false), true, true));
        assertFalse(EventRelay.shouldRelayAdvancement("minecraft:recipes/root", display(true, false), true, true));
        assertTrue(EventRelay.shouldRelayAdvancement("pack:goals/recipes/misc", display(true, false), true, true));
        assertTrue(EventRelay.shouldRelayAdvancement("pack:recipes_extra/foo", display(true, false), true, true));
        assertTrue(EventRelay.shouldRelayAdvancement("pack:recipes/misc/atm_star", display(true, false), true, false));
    }

    @Test
    void nullDisplayNonAnnouncedAndDisabledGameruleStayExcluded() {
        assertFalse(EventRelay.shouldRelayAdvancement("pack:goals/x", display(false, false), true, true));
        assertFalse(EventRelay.shouldRelayAdvancement("pack:goals/x", null, true, true));
        assertFalse(EventRelay.shouldRelayAdvancement("pack:goals/x", display(true, false), false, true));
        assertFalse(EventRelay.shouldRelayAdvancement("pack:goals/x", display(false, false), false, false));
    }
}
