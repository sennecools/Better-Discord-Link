package com.betterdiscordlink.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.minecraft.BigDigits;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LoginGateTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Style style(Component message, String text) {
        List<Component> matches = message.getSiblings().stream().filter(part -> part.getString().strip().equals(text)).toList();
        assertEquals(1, matches.size(), message::toString);
        return matches.getFirst().getStyle();
    }

    /** Rows of cells as the client lays them out: a full block is 9 px wide, a space 4 px and a bold space 5 px. */
    private static List<String> cells(Component message) {
        StringBuilder pixels = new StringBuilder();
        message.visit((style, text) -> {
            for (char c : text.toCharArray()) {
                if (c == '\u2588') {
                    assertEquals(false, style.isBold() || style.isUnderlined() || style.isStrikethrough());
                    pixels.append("#".repeat(9));
                } else if (c == ' ') {
                    pixels.append(".".repeat(style.isBold() ? 5 : 4));
                } else if (c == '\n') {
                    pixels.append('\n');
                }
            }
            return Optional.empty();
        }, Style.EMPTY);
        return pixels.toString().lines().map(row -> {
            assertEquals(0, row.length() % 9, row);
            StringBuilder cells = new StringBuilder();
            for (int x = 0; x < row.length(); x += 9) {
                String cell = row.substring(x, x + 9);
                assertTrue(cell.equals("#########") || cell.equals("........."), row);
                cells.append(cell.charAt(0));
            }
            return cells.toString();
        }).toList();
    }

    @Test
    void defaultMessageShowsTheCodeLargeAndAsText() {
        Component message = LoginGate.verification(Config.DEFAULT_VERIFICATION_MESSAGE, "482910", " https://discord.gg/example ");
        List<String> lines = message.getString().lines().toList();
        assertEquals("One step left!", lines.get(1));
        assertEquals("1.  Join our Discord:  discord.gg/example", lines.get(11));
        assertEquals("2.  Type there:  /verify 482910", lines.get(13));
        assertEquals("Then join again. You only do this once.", lines.get(16));
        assertEquals(17, lines.size());
        assertEquals(Style.EMPTY.withColor(ChatFormatting.WHITE).withBold(true), style(message, "One step left!"));
        assertEquals(Style.EMPTY.withColor(0x5CE1FF), style(message, "discord.gg/example"));
        assertEquals(Style.EMPTY.withColor(0x6DFF7A), style(message, "/verify 482910"));
    }

    @Test
    void everyRowOfTheLargeCodeIsEquallyWide() {
        assertEquals(List.of(
                "#.#.###.###.###..#..###",
                "#.#.#.#...#.#.#.##..#.#",
                "###.###.###.###..#..#.#",
                "..#.#.#.#.....#..#..#.#",
                "..#.###.###.###.###.###"), cells(LoginGate.verification("{big_code}", "482910", "")));
        assertEquals(List.of(
                "###.###.###.###",
                "..#.#...#.....#",
                "###.###.###...#",
                "..#...#.#.#...#",
                "###.###.###...#"), cells(LoginGate.verification("&l&n&m{big_code}", "3567", "")));
    }

    @Test
    void theLargeCodeRunsFromGoldToOrange() {
        List<Integer> colors = BigDigits.render("888888").getSiblings().stream()
                .filter(part -> part.getString().equals("\u2588"))
                .map(part -> part.getStyle().getColor().getValue())
                .toList();
        assertEquals(0xFFD84A, colors.getFirst());
        assertTrue(colors.stream().allMatch(color -> color >> 16 == 0xFF && (color >> 8 & 0xFF) <= 0xD8
                && (color >> 8 & 0xFF) >= 0x9F), colors::toString);
        assertTrue(colors.stream().anyMatch(color -> (color >> 8 & 0xFF) < 0xA8), colors::toString);
    }

    @Test
    void aCodeThatIsNotOnlyDigitsKeepsThePlainText() {
        assertEquals("""
                This server is whitelisted!

                1. Join our Discord
                discord.gg/example

                2. Run this command on Discord
                /verify AB12""", LoginGate.verification(Config.DEFAULT_VERIFICATION_MESSAGE, "AB12",
                "https://discord.gg/example").getString());
        assertEquals("Code AB12", LoginGate.verification("Code {big_code}", "AB12", "").getString());
    }

    @Test
    void linesThatOnlyShowTheInviteAreLeftOutWithoutOne() {
        for (String invite : Stream.of("", "  ").toList()) {
            List<String> lines = LoginGate.verification(Config.DEFAULT_VERIFICATION_MESSAGE, "000123", invite)
                    .getString().lines().toList();
            assertEquals("1.  Join our Discord", lines.get(11));
            assertEquals("2.  Type there:  /verify 000123", lines.get(13));
            assertEquals("""
                    This server is whitelisted!

                    1. Join our Discord

                    2. Run this command on Discord
                    /verify 000123""", LoginGate.verification(Config.PREVIOUS_VERIFICATION_MESSAGE, "000123", invite).getString());
        }
        assertEquals("Run /verify 000123 at our Discord",
                LoginGate.verification("Run /verify {code} at {invite} our Discord", "000123", null).getString());
    }

    @Test
    void gradientAndHexWorkInTheMessage() {
        Component message = LoginGate.verification("<gradient:#FF0000:#0000FF>ab</gradient>\n<#00FF00>{code}", "482910", "");
        assertEquals("ab\n482910", message.getString());
        assertTrue(message.getSiblings().contains(Component.literal("482910").withStyle(Style.EMPTY.withColor(0x00FF00))));
    }
}
