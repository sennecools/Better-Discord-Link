package com.betterdiscordlink.minecraft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChatFormatTest {
    @Test
    void serverAnnouncementsHaveAnIdentityAndRespectWireLimits() {
        var line = "x".repeat(4095) + "🌐";
        var data = Session.chatPayload(null, line + "overflow", true, "tellraw");
        assertEquals("00000000-0000-0000-0000-000000000000", data.get("uuid").getAsString());
        assertEquals("Server", data.get("name").getAsString());
        assertEquals(line, data.get("text").getAsString());
        assertNull(Session.chatPayload(null, "", true, "say"));
    }

    @Test
    void stripsLegacyFormattingAndControlCharacters() {
        assertEquals("red bold text", ChatFormat.clean("§cred §lbold\n\u0000text", 100));
        assertEquals("abc", ChatFormat.clean("abcdef", 3));
    }

    @Test
    void formatsDiscordMessageWithAttachments() {
        var data = JsonParser.parseString("""
                {"author":"Mod§k","roleColor":"#ff5555","text":"Welcome!","attachments":["image.png",3]}
                """).getAsJsonObject();
        assertEquals("[Discord] Mod: Welcome! [image.png]", ChatFormat.discord(data).getString());
    }

    @Test
    void formatsRemoteMessageWithDecorations() {
        var data = JsonParser.parseString("""
                {"sourceServer":"atm10","sourceLabel":"ATM10","name":"senne1009","level":100,"starIcon":"★","rank":"Owner","text":"Hello!"}
                """).getAsJsonObject();
        assertEquals("[ATM10] ★100 [Owner] senne1009: Hello!", ChatFormat.remote(data).getString());
    }

    @Test
    void remoteFallsBackToServerIdAndIgnoresWrongTypes() {
        var data = JsonParser.parseString("""
                {"sourceServer":"atm10","name":"Steve","rank":7,"text":"hi"}
                """).getAsJsonObject();
        assertEquals("[atm10] Steve: hi", ChatFormat.remote(data).getString());
    }
}
