package com.betterdiscordlink.minecraft;

import com.google.gson.JsonParser;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void discordReplyShowsInlineMarkerWithQuotedTooltip() {
        var data = JsonParser.parseString("""
                {"author":"Senne","text":"yes!","replyToAuthor":"senne1009","replyToText":"is this fixed?"}
                """).getAsJsonObject();
        var line = ChatFormat.discord(data);
        assertEquals("[Discord] Senne (replying to senne1009): yes!", line.getString());
        assertEquals("Replying to senne1009: is this fixed?", ChatFormat.replyTooltip(data));
        assertTrue(hasHover(line, " (replying to senne1009)"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GRAY), colourOf(line, " (replying to senne1009)"));
    }

    @Test
    void discordReplyWithoutQuotedTextHasNoTooltipAndNonRepliesAreUnchanged() {
        var bare = JsonParser.parseString("""
                {"author":"Senne","text":"yes!","replyToAuthor":"senne1009"}
                """).getAsJsonObject();
        assertEquals("[Discord] Senne (replying to senne1009): yes!", ChatFormat.discord(bare).getString());
        assertEquals("", ChatFormat.replyTooltip(bare));
        assertFalse(hasHover(ChatFormat.discord(bare), " (replying to senne1009)"));
        var plain = JsonParser.parseString("""
                {"author":"Senne","text":"yes!","replyToAuthor":"","replyToText":"stray"}
                """).getAsJsonObject();
        assertEquals("[Discord] Senne: yes!", ChatFormat.discord(plain).getString());
        assertEquals("[Discord] Senne: yes!", ChatFormat.discord(JsonParser.parseString("{\"author\":\"Senne\",\"text\":\"yes!\"}").getAsJsonObject()).getString());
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

    @Test
    void remoteRendersColouredRankWithoutDoubleBrackets() {
        var data = JsonParser.parseString("""
                {"sourceLabel":"StoneBlock 4","name":"senne1009","rank":"&c[Owner]","text":"test"}
                """).getAsJsonObject();
        var line = ChatFormat.remote(data);
        assertEquals("[StoneBlock 4] [Owner] senne1009: test", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), colourOf(line, "[Owner]"));
    }

    @Test
    void remoteWrapsBareRanksAndAcceptsSectionAndHexCodes() {
        assertEquals("[A] [Owner] x: y", ChatFormat.remote(remote("&cOwner")).getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.RED), colourOf(ChatFormat.remote(remote("&cOwner")), "Owner"));
        assertEquals("[A] [Owner] x: y", ChatFormat.remote(remote("§c[Owner]")).getString());
        var hex = ChatFormat.remote(remote("&#ff8800[Owner]"));
        assertEquals("[A] [Owner] x: y", hex.getString());
        assertEquals(TextColor.fromRgb(0xff8800), colourOf(hex, "[Owner]"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.AQUA), colourOf(ChatFormat.remote(remote("Owner")), "Owner"));
        assertEquals("[A] x: y", ChatFormat.remote(remote("&c&l")).getString());
    }

    @Test
    void remoteRendersColouredStarIcon() {
        var data = remote("Owner");
        data.addProperty("starIcon", "&6★");
        data.addProperty("level", 5);
        var line = ChatFormat.remote(data);
        assertEquals("[A] ★5 [Owner] x: y", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GOLD), colourOf(line, "★"));
    }

    @Test
    void discordInviteIsAClickableLink() {
        var line = ChatFormat.invite("https://discord.gg/abc");
        assertEquals("Discord: https://discord.gg/abc", line.getString());
        String url = line.visit((style, content) -> content.equals("https://discord.gg/abc")
                ? Optional.ofNullable(ChatFormat.clickUrl(style)) : Optional.empty(), Style.EMPTY).orElse(null);
        assertEquals("https://discord.gg/abc", url);
        assertTrue(hasHover(line, "https://discord.gg/abc"));
        assertNull(ChatFormat.clickUrl(Style.EMPTY));
    }

    private static com.google.gson.JsonObject remote(String rank) {
        var data = new com.google.gson.JsonObject();
        data.addProperty("sourceLabel", "A");
        data.addProperty("name", "x");
        data.addProperty("rank", rank);
        data.addProperty("text", "y");
        return data;
    }

    private static boolean hasHover(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(style.getHoverEvent() != null) : Optional.empty(),
                Style.EMPTY).orElse(false);
    }

    private static TextColor colourOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(Optional.ofNullable(style.getColor())) : Optional.empty(),
                Style.EMPTY).flatMap(c -> c).orElse(null);
    }
}
