package com.betterdiscordlink.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class DiscordUpdatesTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void messageIdAcceptsOnlyADecimalSnowflakeString() {
        assertEquals("1234567890123456789", DiscordUpdates.messageId(json("{\"discordMessageId\":\"1234567890123456789\"}")));
        assertEquals("12345678901234567890", DiscordUpdates.messageId(json("{\"discordMessageId\":\"12345678901234567890\"}")));
        for (var value : new String[] {"1234567890123456789", "null", "\"\"", "\"0\"", "\"0123\"", "\"-1\"", "\"+1\"", "\" 1\"", "\"1\\n\"",
                "\"1.0\"", "\"0x1f\"", "\"abc\"", "\"\u0661\u0662\"", "\"123456789012345678901\"", "[\"1\"]", "{}"}) {
            assertNull(DiscordUpdates.messageId(json("{\"discordMessageId\":" + value + "}")), value);
        }
        assertNull(DiscordUpdates.messageId(json("{\"messageId\":\"1234567890123456789\"}")));
    }

    @Test
    void editRendersLikeTheOriginalBody() {
        var text = "§csee https://example.com/a_(b), and\\n(http://x.org/p). ok!";
        var original = ChatFormat.discordLine(json("{\"author\":\"Ally\",\"text\":\"" + text + "\"}"));
        var edited = DiscordUpdates.edit(json("{\"newContent\":\"" + text + "\"}"));
        assertEquals("see https://example.com/a_(b), and (http://x.org/p). ok!", edited.getString());
        assertEquals(original.line().getSiblings().get(original.bodyIndex()), edited);
        assertEquals("https://example.com/a_(b)", clickOf(edited, "https://example.com/a_(b)"));
        assertNull(clickOf(edited, "see "));
        assertEquals(ChatFormat.MAX_TEXT,
                DiscordUpdates.edit(json("{\"newContent\":\"" + "x".repeat(ChatFormat.MAX_TEXT + 1) + "\"}")).getString().length());
    }

    @Test
    void editAllowsEmptyContentButNotAMissingOrMistypedField() {
        assertEquals("", DiscordUpdates.edit(json("{\"newContent\":\"\"}")).getString());
        for (var data : new String[] {"{}", "{\"newContent\":null}", "{\"newContent\":7}", "{\"newContent\":true}",
                "{\"newContent\":[\"a\"]}", "{\"newContent\":{}}", "{\"text\":\"a\"}"}) {
            assertNull(DiscordUpdates.edit(json(data)), data);
        }
    }

    @Test
    void reactionsKeepOrderAndPairEmojiWithCounts() {
        var reactions = DiscordUpdates.reactions(json("""
                {"reactions":[{"emoji":"👍","count":3},{"emoji":"<:pepe_1:123456789012345678>","count":1},
                 {"emoji":"<a:party:987654321098765432>","count":2147483647}]}
                """));
        assertEquals(List.of("👍", "<:pepe_1:123456789012345678>", "<a:party:987654321098765432>"), reactions.emoji());
        assertEquals(List.of(3, 1, Integer.MAX_VALUE), reactions.counts());
    }

    @Test
    void anEmptyReactionListClears() {
        var reactions = DiscordUpdates.reactions(json("{\"reactions\":[]}"));
        assertEquals(List.of(), reactions.emoji());
        assertEquals(List.of(), reactions.counts());
    }

    @Test
    void acceptsEveryUnicodeEmojiShapeDiscordSends() {
        for (var emoji : new String[] {
                "\u2764\uFE0F", "\u2764", "\u00A9\uFE0F", "1\uFE0F\u20E3", "#\u20E3",
                Character.toString(0x1F1E6), Character.toString(0x1F1E7) + Character.toString(0x1F1EA),
                Character.toString(0x1F44D) + Character.toString(0x1F3FD),
                Character.toString(0x1F468) + "\u200D" + Character.toString(0x1F469) + "\u200D" + Character.toString(0x1F467),
                Character.toString(0x1F3F3) + "\uFE0F\u200D" + Character.toString(0x1F308),
                Character.toString(0x1F937) + Character.toString(0x1F3FB) + "\u200D\u2642\uFE0F",
                scotland(), Character.toString(0x1FAE9)}) {
            assertNotNull(DiscordUpdates.reactions(reaction(emoji)), emoji);
        }
    }

    @Test
    void rejectsTextThatIsNotASingleEmoji() {
        for (var emoji : new String[] {"", " ", "a", "1", "#", ":thumbsup:", "§c", "👍👍", "👍 ", "👍\n", "👍\u200D", "\uFE0F", "\u200D", "\uD83D",
                "<:pepe:>", "<:pepe:abc>", "<:pepe:0123>", "<:p:123>", "<:pe pe:123>", "<::123>", "<b:pepe:123>", "<:pepe:123", "pepe:123",
                "<:pepe:123456789012345678901>", "<:" + "x".repeat(33) + ":123>", "<:pepe:123><:pepe:123>"}) {
            assertNull(DiscordUpdates.reactions(reaction(emoji)), emoji);
        }
    }

    @Test
    void anyMalformedReactionRejectsTheWholeUpdate() {
        for (var value : new String[] {"null", "{}", "\"👍\"", "3", "[null]", "[\"👍\"]", "[[]]", "[{}]", "[{\"emoji\":\"👍\"}]", "[{\"count\":1}]",
                "[{\"emoji\":7,\"count\":1}]", "[{\"emoji\":null,\"count\":1}]", "[{\"emoji\":\"👍\",\"count\":1},{\"emoji\":\"👎\",\"count\":0}]"}) {
            assertNull(DiscordUpdates.reactions(json("{\"reactions\":" + value + "}")), value);
        }
        for (var count : new String[] {"0", "-1", "1.5", "1.0", "1e2", "2147483648", "\"1\"", "true", "null", "[1]"}) {
            assertNull(DiscordUpdates.reactions(json("{\"reactions\":[{\"emoji\":\"👍\",\"count\":" + count + "}]}")), count);
        }
        assertNull(DiscordUpdates.reactions(json("{}")));
    }

    private static String scotland() {
        var flag = new StringBuilder().appendCodePoint(0x1F3F4);
        "gbsct".chars().forEach(letter -> flag.appendCodePoint(0xE0000 + letter));
        return flag.appendCodePoint(0xE007F).toString();
    }

    private static JsonObject reaction(String emoji) {
        var entry = new JsonObject();
        entry.addProperty("emoji", emoji);
        entry.addProperty("count", 1);
        var entries = new JsonArray();
        entries.add(entry);
        var data = new JsonObject();
        data.add("reactions", entries);
        return data;
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static String clickOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(Optional.ofNullable(ChatFormat.clickUrl(style))) : Optional.empty(),
                Style.EMPTY).flatMap(url -> url).orElse(null);
    }
}
