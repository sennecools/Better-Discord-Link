package com.betterdiscordlink.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.betterdiscordlink.config.Config;
import java.util.List;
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

    @Test
    void defaultMessageIsStyledAndCarriesInviteAndCode() {
        Component message = LoginGate.verification(Config.DEFAULT_VERIFICATION_MESSAGE, "482910", " https://discord.gg/example ");
        assertEquals("""
                This server is whitelisted!

                1. Join our Discord
                discord.gg/example

                2. Run this command on Discord
                /verify 482910""", message.getString());
        assertEquals(Style.EMPTY.withColor(ChatFormatting.GOLD).withBold(true), style(message, "This server is whitelisted!"));
        assertEquals(Style.EMPTY.withColor(ChatFormatting.AQUA).withUnderlined(true), style(message, "discord.gg/example"));
        assertEquals(Style.EMPTY.withColor(ChatFormatting.GREEN).withBold(true), style(message, "/verify 482910"));
    }

    @Test
    void linesThatOnlyShowTheInviteAreLeftOutWithoutOne() {
        for (String invite : Stream.of("", "  ").toList()) {
            assertEquals("""
                    This server is whitelisted!

                    1. Join our Discord

                    2. Run this command on Discord
                    /verify 000123""", LoginGate.verification(Config.DEFAULT_VERIFICATION_MESSAGE, "000123", invite).getString());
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
