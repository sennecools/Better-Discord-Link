package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.config.Config.JoinLeaveMessages;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JoinLeaveMessageTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static List<TextColor> colors(Component line) {
        return line.getSiblings().stream().map(part -> part.getStyle().getColor()).toList();
    }

    private static List<TextColor> colors(ChatFormatting... colors) {
        return Stream.of(colors).map(TextColor::fromLegacyFormat).toList();
    }

    @Test
    void defaultLinesAreColoured() {
        Component join = Session.joinLeaveLine(JoinLeaveMessages.DEFAULT_JOIN, "Steve", "Survival", "");
        assertEquals("+ Steve joined", join.getString());
        assertEquals(colors(ChatFormatting.GREEN, ChatFormatting.WHITE, ChatFormatting.GRAY), colors(join));
        Component leave = Session.joinLeaveLine(JoinLeaveMessages.DEFAULT_LEAVE, "Steve", "Survival", "");
        assertEquals("- Steve left", leave.getString());
        assertEquals(colors(ChatFormatting.RED, ChatFormatting.WHITE, ChatFormatting.GRAY), colors(leave));
    }

    @Test
    void rankIsBracketedInItsOwnColourAndServerIsFilledIn() {
        Component line = Session.joinLeaveLine("{rank} &f{player} &7joined {server}", "Steve", "Survival", "&6Owner");
        assertEquals("[Owner] Steve joined Survival", line.getString());
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.GOLD), line.getSiblings().get(1).getStyle().getColor());
    }

    @Test
    void missingRankLeavesNoGap() {
        assertEquals("Steve joined", Session.joinLeaveLine("{rank} {player} joined", "Steve", "Survival", "").getString());
    }

    @Test
    void discordTextCarriesNoColourMarkup() {
        assertEquals("[VIP] Steve joined the server", Session.joinLeaveLine(
                "&a{rank} <gradient:#FF0000:#0000FF>{player}</gradient> <#00FF00>joined the server", "Steve", "Survival", "&bVIP").getString());
    }
}
