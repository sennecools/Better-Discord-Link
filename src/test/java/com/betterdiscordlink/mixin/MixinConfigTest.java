package com.betterdiscordlink.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MixinConfigTest {
    private static JsonObject config() throws IOException {
        try (InputStream in = MixinConfigTest.class.getClassLoader().getResourceAsStream("betterdiscordlink.mixins.json")) {
            assertNotNull(in, "betterdiscordlink.mixins.json must be on the classpath");
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test
    void serverOnlyRequiredConfigWithStrictInjectors() throws IOException {
        JsonObject config = config();
        assertTrue(config.get("required").getAsBoolean());
        assertEquals("JAVA_21", config.get("compatibilityLevel").getAsString());
        assertEquals(1, config.getAsJsonObject("injectors").get("defaultRequire").getAsInt());
        assertFalse(config.has("client"));
        assertFalse(config.has("mixins"));
    }

    @Test
    void everyListedMixinExistsAndHelpersStayOutsideTheMixinPackage() throws IOException {
        JsonObject config = config();
        String mixinPackage = config.get("package").getAsString();
        List<String> names = new ArrayList<>();
        for (JsonElement element : config.getAsJsonArray("server")) {
            names.add(element.getAsString());
        }
        assertEquals(List.of("LoginDisconnectMixin", "PlayerDisconnectMixin", "PlayerListMixin", "AdvancementProgressAccessor",
                "TellRawCommandMixin"), names);
        for (String name : names) {
            String resource = (mixinPackage + "." + name).replace('.', '/') + ".class";
            assertNotNull(getClass().getClassLoader().getResource(resource), resource);
        }
        for (Class<?> helper : List.of(JoinLeaveBroadcast.class, LoginGate.class, PrivateDenials.class, TellrawRelay.class)) {
            assertFalse(helper.getName().startsWith(mixinPackage + "."), helper.getName());
        }
    }
}
