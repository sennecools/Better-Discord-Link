package com.betterdiscordlink.transport.discord;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordTextTest {
    @Test
    void escapeNeutralizesMarkdownAndMinecraftFormatting() {
        assertEquals("\\*\\*bold\\*\\* \\_x\\_ \\[link\\](http://a)", DiscordText.escape("§l**bold** _x_ [link](http://a)"));
        assertEquals("\\# heading", DiscordText.escape("# heading"));
        assertEquals("\\- item a-b", DiscordText.escape("- item a-b"));
    }

    @Test
    void clipNeverSplitsSurrogatePairs() {
        assertEquals("aaaaaaaa…", DiscordText.clip("a".repeat(8) + "😀😀", 10));
        assertEquals("abcd…", DiscordText.clip("abcdefghijk", 5));
        assertEquals("short", DiscordText.clip("short", 10));
    }

    @Test
    void renderResolvesMentionsAndEmojiWithSafeFallbacks() {
        String rendered = DiscordText.render("hi <@1> <@!2> <@&3> <#4> <:wave:5> <@9>",
                Map.of("1", "Alice", "2", "Bob"), Map.of("3", "Admin"), Map.of("4", "general"));
        assertEquals("hi @Alice @Bob @Admin #general :wave: @unknown-user", rendered);
    }

    @Test
    void codeBlocksStayUnderLimitAndCannotBreakFence() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            lines.add("[12:00:00 INFO] line " + i + " ``` " + "x".repeat(40));
        }
        List<String> blocks = DiscordText.codeBlocks(lines);
        assertTrue(blocks.size() > 1);
        for (String block : blocks) {
            assertTrue(block.length() <= DiscordText.LIMIT, "block too long: " + block.length());
            assertTrue(block.startsWith("```\n") && block.endsWith("\n```"));
            assertEquals(2, block.split("```", -1).length - 1);
        }
        assertEquals(List.of("```\n" + "y".repeat(10) + "\n```"), DiscordText.codeBlocks(List.of("y".repeat(10))));
        assertTrue(DiscordText.codeBlocks(List.of("z".repeat(5000))).get(0).length() <= DiscordText.LIMIT);
    }

    @Test
    void eventsFormatWithEscapedNames() {
        assertEquals("📥 **\\_Steve\\_** joined the game", DiscordText.event(event("join", "_Steve_", null), false));
        assertEquals("💀 Steve fell", DiscordText.event(event("death", "Steve", "Steve fell"), false));
        assertEquals("🔴 Server stopped", DiscordText.event(event("stopped", null, null), false));
        JsonObject advancement = event("advancement", "Steve", null);
        advancement.addProperty("advancementTitle", "Diamonds!");
        advancement.addProperty("advancementDesc", "Acquire diamonds");
        assertEquals("🏆 **Steve** has made the advancement **Diamonds!**\n-# Acquire diamonds", DiscordText.event(advancement, false));
        assertEquals("🛠 Maintenance mode enabled: Back soon",
                DiscordText.event(event("maintenance", null, "Maintenance mode enabled: Back soon"), false));
        assertNull(DiscordText.event(event("unknown", "Steve", null), false));
    }

    @Test
    void customJoinAndLeaveTextReplacesTheBuiltInLine() {
        JsonObject join = event("join", "_Steve_", "[VIP] _Steve_ joined Survival");
        assertEquals("📥 [VIP] _Steve_ joined Survival".replace("_", "\\_").replace("[", "\\[").replace("]", "\\]"), DiscordText.event(join, true));
        assertEquals("📥 **\\_Steve\\_** joined the game", DiscordText.event(join, false));
        assertEquals("📤 Steve went home", DiscordText.event(event("leave", "Steve", "Steve went home"), true));
        assertEquals("📤 **Steve** left the game", DiscordText.event(event("leave", "Steve", "Steve went home"), false));
    }

    private static JsonObject event(String kind, String name, String text) {
        JsonObject data = new JsonObject();
        data.addProperty("event", kind);
        if (name != null) {
            data.addProperty("name", name);
        }
        if (text != null) {
            data.addProperty("text", text);
        }
        return data;
    }
}
