package com.betterdiscordlink.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StyledTextTest {
    record Part(String text, Style style) {
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static List<Part> parts(String template) {
        return parts(StyledText.render(template, Map.of()));
    }

    private static List<Part> parts(Component component) {
        List<Part> parts = new ArrayList<>();
        component.visit((style, text) -> {
            parts.add(new Part(text, style));
            return Optional.empty();
        }, Style.EMPTY);
        return parts;
    }

    private static Style color(ChatFormatting color) {
        return Style.EMPTY.withColor(color);
    }

    private static Style color(int rgb) {
        return Style.EMPTY.withColor(rgb);
    }

    @Test
    void legacyCodesStyleTextAndAColourResetsFormats() {
        assertEquals(List.of(
                new Part("gold", color(ChatFormatting.GOLD).withBold(true)),
                new Part("aqua", color(ChatFormatting.AQUA).withUnderlined(true)),
                new Part("grey", color(ChatFormatting.GRAY).withItalic(true)),
                new Part("plain", Style.EMPTY)), parts("&6&lgold&b&naqua&7&ogrey&rplain"));
    }

    @Test
    void hexKeepsFormatsInBothNotations() {
        assertEquals(List.of(new Part("a", color(0x12ABEF).withBold(true)), new Part("b", color(0xFF0000).withBold(true))),
                parts("&l<#12abEF>a&#FF0000b"));
    }

    @Test
    void gradientRunsFromTheFirstToTheLastCharacterAndEndsAtItsTag() {
        assertEquals(List.of(new Part("a", color(0x000000)), new Part("b", color(0x323232)), new Part("c", color(0x646464)),
                new Part("d", color(ChatFormatting.RED))), parts("&c<gradient:#000000:#646464>abc</gradient>d"));
    }

    @Test
    void gradientKeepsFormatsAndDoesNotSplitEmoji() {
        assertEquals(List.of(new Part("👨‍👩‍👧", color(0xFF0000).withBold(true)), new Part("x", color(0x0000FF).withBold(true))),
                parts("<gradient:#FF0000:#0000FF>&l👨‍👩‍👧x</gradient>"));
        assertEquals(List.of(new Part("a", color(0xFF0000))), parts("<gradient:#FF0000:#0000FF>a</gradient>"));
    }

    @Test
    void newlinesSurviveAndUnknownMarkupStaysVisible() {
        String text = "one\n\ntwo & three {unknown} <#12345> <gradient:#FF0000:#0000FF>open &z";
        assertEquals(text, StyledText.render(text, Map.of()).getString());
    }

    @Test
    void valuesTakeTheSurroundingStyleButTheirMarkupStaysLiteral() {
        Map<String, Component> values = Map.of("player", Component.literal("&cSteve{code}<#FF0000>"));
        assertEquals(List.of(new Part("&cSteve{code}<#FF0000>", color(ChatFormatting.WHITE).withBold(true))),
                parts(StyledText.render("&f&l{player}", values)));
    }

    @Test
    void valueWithItsOwnColourKeepsItInsideAGradient() {
        Map<String, Component> values = Map.of("rank", Component.literal("VIP").withStyle(ChatFormatting.GREEN),
                "player", Component.literal("ab"));
        assertEquals(List.of(new Part("VIP", color(ChatFormatting.GREEN)), new Part("a", color(0x4B4B4B)), new Part("b", color(0x646464))),
                parts(StyledText.render("<gradient:#000000:#646464>{rank}{player}</gradient>", values)));
    }

    @Test
    void emptyValueTakesTheSpaceBehindIt() {
        assertEquals("+ Steve", StyledText.render("+ {rank} {player}",
                Map.of("rank", Component.empty(), "player", Component.literal("Steve"))).getString());
    }
}
