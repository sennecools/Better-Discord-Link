package com.betterdiscordlink.mixin;

import com.betterdiscordlink.minecraft.RuntimeBridge;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ComponentArgument;
import net.minecraft.network.chat.Component;
//? if <1.21.5 {
import net.minecraft.network.chat.ComponentUtils;
//?}
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TellrawRelay {
    static final String TARGETS = "targets";
    static final String MESSAGE = "message";
    static final String ALL_PLAYERS = "@a";
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");

    private TellrawRelay() {
    }

    public static Command<CommandSourceStack> wrap(Command<CommandSourceStack> command) {
        return context -> {
            int result = command.run(context);
            if (targetsAllPlayers(context)) {
                relay(context);
            }
            return result;
        };
    }

    static boolean targetsAllPlayers(CommandContext<?> context) {
        for (ParsedCommandNode<?> node : context.getNodes()) {
            if (TARGETS.equals(node.getNode().getName())) {
                return ALL_PLAYERS.equals(node.getRange().get(context.getInput()));
            }
        }
        return false;
    }

    private static void relay(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        Component message;
        try {
            //? if >=1.21.5 {
            /*message = ComponentArgument.getResolvedComponent(context, MESSAGE);*/
            //?} else {
            message = ComponentUtils.updateForEntity(source, ComponentArgument.getComponent(context, MESSAGE), source.getEntity(), 0);
            //?}
        } catch (CommandSyntaxException e) {
            LOGGER.debug("Not relaying /tellraw: its text does not resolve for the command source ({})", e.getMessage());
            return;
        }
        RuntimeBridge.announcement(source.getPlayer(), message.getString(), "tellraw");
    }
}
