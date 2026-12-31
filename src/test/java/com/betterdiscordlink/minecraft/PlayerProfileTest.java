package com.betterdiscordlink.minecraft;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlayerProfileTest {
    @Test
    void starMustBeAnExactNonRecipePathComponent() {
        assertTrue(PlayerProfile.isAtmStar("pack:atm_star"));
        assertTrue(PlayerProfile.isAtmStar("pack:goals/atmstar"));
        assertFalse(PlayerProfile.isAtmStar("pack:recipes/misc/atm_star"));
        assertFalse(PlayerProfile.isAtmStar("pack:atm_star_fragment"));
    }

    private static String texture(String url) {
        String json = """
                {"textures":{"SKIN":{"url":"%s"}}}
                """.formatted(url);
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void onlyExportsCanonicalMinecraftTextures() {
        JsonObject data = new JsonObject();
        String path = "textures.minecraft.net/texture/" + "a".repeat(64);
        assertFalse(PlayerProfile.addSkin(data, "bad!"));
        assertFalse(PlayerProfile.addSkin(data, texture("https://evil.example/" + path)));
        assertFalse(PlayerProfile.addSkin(data, texture("https://" + path + "?token=secret")));
        assertEquals(0, data.size());
        assertTrue(PlayerProfile.addSkin(data, texture("http://" + path)));
        assertEquals("https://" + path, data.get("skinUrl").getAsString());
    }

    @Test
    void counterAggregatesStayInSigned64BitRange() {
        assertEquals(6_000_000_000L, PlayerProfile.saturatingAdd(3_000_000_000L, 3_000_000_000L));
        assertEquals(Long.MAX_VALUE, PlayerProfile.saturatingAdd(Long.MAX_VALUE - 1, 5));
        assertEquals(7, PlayerProfile.saturatingAdd(7, -1));
    }

    @Test
    void counterIsExportedAsLongAndNegativeStaysUnknown() {
        JsonObject data = new JsonObject();
        PlayerProfile.addCounter(data, "distanceCm", Long.MAX_VALUE);
        PlayerProfile.addCounter(data, "deaths", 0);
        PlayerProfile.addCounter(data, "mobKills", -1);
        assertEquals(Long.MAX_VALUE, data.get("distanceCm").getAsLong());
        assertEquals(0, data.get("deaths").getAsLong());
        assertFalse(data.has("mobKills"));
    }
}
