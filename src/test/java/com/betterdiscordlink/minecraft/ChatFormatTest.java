package com.betterdiscordlink.minecraft;

import com.google.gson.JsonParser;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatFormatTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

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
    void avatarUrlIsATooltipOnTheSenderNameAndLeavesTheTextUnchanged() {
        var avatar = "https://cdn.discordapp.com/avatars/80351110224678912/8342729096ea3675442027381ff50dfe.png?size=64";
        var data = JsonParser.parseString("""
                {"author":"SenNerd","roleColor":"#ff5555","text":"hi","replyToText":"quoted"}
                """).getAsJsonObject();
        var plain = ChatFormat.discord(data).getString();
        data.addProperty("avatarUrl", avatar);
        var line = ChatFormat.discord(data);
        assertEquals(plain, line.getString());
        assertEquals("SenNerd\n" + avatar, hoverOf(line, "SenNerd"));
        assertNull(clickOf(line, "SenNerd"));
        assertEquals(TextColor.fromRgb(0xff5555), colourOf(line, "SenNerd"));
        assertNull(hoverOf(line, "[Discord] "));
    }

    @Test
    void aMissingOrUnsafeAvatarUrlAddsNoTooltip() {
        for (var field : new String[] {"", ",\"avatarUrl\":null", ",\"avatarUrl\":\"javascript:alert(1)\"", ",\"avatarUrl\":7"}) {
            var line = ChatFormat.discord(JsonParser.parseString("{\"author\":\"Ally\",\"text\":\"hi\"" + field + "}").getAsJsonObject());
            assertEquals("[Discord] Ally: hi", line.getString());
            assertNull(hoverOf(line, "Ally"));
        }
    }

    @Test
    void attachmentLinksAreClickableWithFilenameAndUrlTooltip() {
        var data = JsonParser.parseString("""
                {"author":"Ally","text":"look","attachmentLinks":[{"name":"image.png","url":"https://cdn.example.com/a/image.png?x=1"}],"attachments":["ignored.png"]}
                """).getAsJsonObject();
        var line = ChatFormat.discord(data);
        assertEquals("[Discord] Ally: look [image.png]", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.AQUA), colourOf(line, "[image.png]"));
        assertEquals("https://cdn.example.com/a/image.png?x=1", clickOf(line, "[image.png]"));
        assertEquals("Open image.png\nhttps://cdn.example.com/a/image.png?x=1", hoverOf(line, "[image.png]"));
    }

    @Test
    void plainStringAttachmentsStayUnclickable() {
        var line = ChatFormat.discord(JsonParser.parseString("""
                {"author":"Ally","text":"hi","attachments":["image.png"]}
                """).getAsJsonObject());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY), colourOf(line, " [image.png]"));
        assertNull(clickOf(line, " [image.png]"));
    }

    @Test
    void attachmentObjectsWithoutAnHttpUrlRenderPlain() {
        var line = ChatFormat.discord(JsonParser.parseString("""
                {"author":"Ally","text":"hi","attachments":[{"name":"evil.png","url":"javascript:alert(1)"},{"name":"passwd","url":"file:///etc/passwd"},{"name":"nohost","url":"https:///x"}]}
                """).getAsJsonObject());
        assertEquals("[Discord] Ally: hi [evil.png] [passwd] [nohost]", line.getString());
        for (var name : new String[] {" [evil.png]", " [passwd]", " [nohost]"}) {
            assertEquals(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY), colourOf(line, name));
            assertNull(clickOf(line, name));
        }
    }

    @Test
    void linksInMessageTextAreClickableWithoutTrailingPunctuation() {
        var line = ChatFormat.discord(JsonParser.parseString("""
                {"author":"Ally","text":"see https://example.com/a_(b), and (http://x.org/p). ok!"}
                """).getAsJsonObject());
        assertEquals("[Discord] Ally: see https://example.com/a_(b), and (http://x.org/p). ok!", line.getString());
        assertEquals("https://example.com/a_(b)", clickOf(line, "https://example.com/a_(b)"));
        assertEquals("http://x.org/p", clickOf(line, "http://x.org/p"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.AQUA), colourOf(line, "http://x.org/p"));
        assertEquals("Open link", hoverOf(line, "http://x.org/p"));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.WHITE), colourOf(line, "see "));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.WHITE), colourOf(line, "). ok!"));
        assertNull(clickOf(line, "see "));
    }

    @Test
    void discordReplyStacksQuotedHeaderAboveTheMessage() {
        var data = JsonParser.parseString("""
                {"author":"SenNerd","roleColor":"#ff5555","text":"replying in discord","replyToAuthor":"[All of Create] [Owner] senne1009","replyToText":"is this fixed?"}
                """).getAsJsonObject();
        var line = ChatFormat.discord(data);
        assertEquals("  \u250C\u2500 Reply: is this fixed?\n[Discord] SenNerd: replying in discord", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY), colourOf(line, "  \u250C\u2500 "));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GRAY), colourOf(line, "Reply: "));
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GRAY), colourOf(line, "is this fixed?"));
        assertTrue(italicOf(line, "is this fixed?"));
        assertEquals(TextColor.fromRgb(0xff5555), colourOf(line, "SenNerd"));
        assertEquals("Replying to [All of Create] [Owner] senne1009\nis this fixed?", hoverOf(line, "is this fixed?"));
        assertEquals(hoverOf(line, "is this fixed?"), hoverOf(line, "Reply: "));
        assertEquals(hoverOf(line, "is this fixed?"), ChatFormat.replyTooltip(data));
        assertNull(hoverOf(line, "SenNerd"));
        assertFalse(line.getString().contains("replying to"));
    }

    @Test
    void discordReplyTruncatesLongQuoteButKeepsFullTextInTooltip() {
        var quoted = "word ".repeat(80);
        var data = JsonParser.parseString("{\"author\":\"Senne\",\"text\":\"yes!\",\"replyToAuthor\":\"Bob\"}").getAsJsonObject();
        data.addProperty("replyToText", quoted);
        var line = ChatFormat.discord(data);
        var full = ChatFormat.clean(quoted, 256);
        assertTrue(full.length() > 200 && full.length() <= 256);
        var snippet = full.substring(0, 45) + "...";
        assertEquals(48, snippet.length());
        assertEquals("  \u250C\u2500 Reply: " + snippet + "\n[Discord] Senne: yes!", line.getString());
        assertEquals("Replying to Bob\n" + full, hoverOf(line, snippet));
        var exact = "x".repeat(48);
        data.addProperty("replyToText", exact);
        assertTrue(ChatFormat.discord(data).getString().startsWith("  \u250C\u2500 Reply: " + exact + "\n"));
    }

    @Test
    void discordReplyToAttachmentOnlyMessageShowsPlaceholder() {
        var data = JsonParser.parseString("""
                {"author":"Senne","text":"nice pic","replyToAuthor":"senne1009","replyToText":""}
                """).getAsJsonObject();
        var line = ChatFormat.discord(data);
        assertEquals("  \u250C\u2500 Reply: (attachment)\n[Discord] Senne: nice pic", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY), colourOf(line, "(attachment)"));
        assertTrue(italicOf(line, "(attachment)"));
        assertEquals("Replying to senne1009", hoverOf(line, "(attachment)"));
    }

    @Test
    void discordReplyWithOnlyQuotedTextHasAnonymousTooltip() {
        var data = JsonParser.parseString("""
                {"author":"Senne","text":"yes!","replyToAuthor":"","replyToText":"is this fixed?"}
                """).getAsJsonObject();
        var line = ChatFormat.discord(data);
        assertEquals("  \u250C\u2500 Reply: is this fixed?\n[Discord] Senne: yes!", line.getString());
        assertEquals("Replying to:\nis this fixed?", hoverOf(line, "is this fixed?"));
    }

    @Test
    void discordNonReplyStaysOnASingleLine() {
        var blank = JsonParser.parseString("""
                {"author":"Senne","text":"hello","replyToAuthor":"","replyToText":""}
                """).getAsJsonObject();
        assertEquals("[Discord] Senne: hello", ChatFormat.discord(blank).getString());
        assertEquals("", ChatFormat.replyTooltip(blank));
        var absent = JsonParser.parseString("{\"author\":\"Senne\",\"text\":\"hello\",\"attachments\":[\"a.png\"]}").getAsJsonObject();
        var line = ChatFormat.discord(absent).getString();
        assertEquals("[Discord] Senne: hello [a.png]", line);
        assertFalse(line.contains("\n"));
    }

    @Test
    void discordLineLocatesTheBodyBetweenPrefixAndAttachments() {
        for (var reply : new String[] {"", ",\"replyToAuthor\":\"Bob\",\"replyToText\":\"quoted\""}) {
            for (var text : new String[] {"see https://example.com/a now", ""}) {
                var data = JsonParser.parseString("{\"author\":\"Ally\",\"text\":\"" + text + "\",\"attachments\":[\"a.png\",\"b.png\"]"
                        + reply + "}").getAsJsonObject();
                var discord = ChatFormat.discordLine(data);
                var siblings = discord.line().getSiblings();
                assertEquals(text, siblings.get(discord.bodyIndex()).getString());
                assertEquals(": ", siblings.get(discord.bodyIndex() - 1).getString());
                assertEquals(" [a.png]", siblings.get(discord.bodyIndex() + 1).getString());
                assertEquals(discord.bodyIndex() + 3, siblings.size());
                assertEquals(ChatFormat.discord(data), discord.line());
            }
        }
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

    private static String hoverOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(Optional.ofNullable(ChatFormat.hoverText(style))) : Optional.empty(),
                Style.EMPTY).flatMap(h -> h).orElse(null);
    }

    private static String clickOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(Optional.ofNullable(ChatFormat.clickUrl(style))) : Optional.empty(),
                Style.EMPTY).flatMap(c -> c).orElse(null);
    }

    private static boolean italicOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(style.isItalic()) : Optional.empty(),
                Style.EMPTY).orElse(false);
    }

    private static TextColor colourOf(Component line, String text) {
        return line.visit((style, content) -> content.equals(text) ? Optional.of(Optional.ofNullable(style.getColor())) : Optional.empty(),
                Style.EMPTY).flatMap(c -> c).orElse(null);
    }
}
