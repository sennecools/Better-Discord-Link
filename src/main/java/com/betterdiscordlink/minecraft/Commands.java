package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.betterdiscordlink.config.Config;
import com.betterdiscordlink.core.IdentitySnapshot;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class Commands {
    private static final String DISABLED = "Better Discord Link is disabled.";

    private Commands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(net.minecraft.commands.Commands.literal("global")
                .executes(Commands::toggle)
                .then(net.minecraft.commands.Commands.literal("toggle").executes(Commands::toggle)));
        dispatcher.register(net.minecraft.commands.Commands.literal("g")
                .then(net.minecraft.commands.Commands.argument("message", StringArgumentType.greedyString())
                        .executes(Commands::once)));
        dispatcher.register(net.minecraft.commands.Commands.literal("bdl")
                .requires(Commands::isOperator)
                .then(net.minecraft.commands.Commands.literal("status").executes(Commands::status))
                .then(net.minecraft.commands.Commands.literal("reload").executes(Commands::reload))
                .then(net.minecraft.commands.Commands.literal("maintenance")
                        .then(net.minecraft.commands.Commands.literal("on").executes(context -> maintenance(context, true)))
                        .then(net.minecraft.commands.Commands.literal("off").executes(context -> maintenance(context, false)))
                        .then(net.minecraft.commands.Commands.literal("status").executes(Commands::maintenanceStatus))));
        dispatcher.register(net.minecraft.commands.Commands.literal("discord").executes(Commands::discord));
        dispatcher.register(net.minecraft.commands.Commands.literal("verify")
                .executes(Commands::verify)
                .then(net.minecraft.commands.Commands.literal("info").executes(Commands::verify)));
    }

    private static int toggle(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            return fail(context, DISABLED);
        }
        if (!bridge.globalEnabled()) {
            return fail(context, "Global chat is disabled on this network.");
        }
        boolean enabled = bridge.toggle(player.getUUID());
        reply(context, enabled ? "Global chat enabled: your messages are shared across the network."
                : "Global chat disabled: your messages stay on this server and remote chat is hidden.", false);
        return enabled ? 1 : 0;
    }

    private static int once(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Session session = RuntimeBridge.session();
        if (session == null) {
            return fail(context, DISABLED);
        }
        if (!session.bridge().globalEnabled()) {
            return fail(context, "Global chat is disabled on this network.");
        }
        String text = ChatFormat.clean(StringArgumentType.getString(context, "message"), ChatFormat.MAX_TEXT);
        if (text.isEmpty()) {
            return fail(context, "Message is empty.");
        }
        if (!session.chat(player, text, true, "chat")) {
            return fail(context, "Global chat is not connected right now; message not sent.");
        }
        JsonObject local = new JsonObject();
        local.addProperty("name", player.getScoreboardName());
        local.addProperty("text", text);
        context.getSource().getServer().getPlayerList().broadcastSystemMessage(ChatFormat.global(local), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            reply(context, "Better Discord Link: " + RuntimeBridge.describe(), false);
            return 0;
        }
        IdentitySnapshot snapshot = bridge.snapshot();
        reply(context, "Better Discord Link: " + RuntimeBridge.describe()
                + "\nConnected: " + (bridge.connected() ? "yes" : "no")
                + "\nRevision: " + bridge.revision()
                + "\nLinked accounts: " + snapshot.links().size()
                + "\nGlobal chat: " + (bridge.globalEnabled() ? "enabled" : "disabled")
                + "\nBoot ID: " + bridge.bootId(), false);
        return 1;
    }

    private static int reload(CommandContext<CommandSourceStack> context) {
        reply(context, RuntimeBridge.reload(), true);
        return 1;
    }

    private static int maintenance(CommandContext<CommandSourceStack> context, boolean enabled) {
        if (!RuntimeBridge.setMaintenance(enabled)) {
            return fail(context, "Could not save maintenance mode; see the server log.");
        }
        reply(context, "Maintenance mode " + (enabled ? "enabled" : "disabled") + ".", true);
        return 1;
    }

    private static int maintenanceStatus(CommandContext<CommandSourceStack> context) {
        Config config = RuntimeBridge.maintenanceConfig();
        if (config == null) {
            return fail(context, "Maintenance mode status is unavailable: Better Discord Link is not loaded.");
        }
        reply(context, "Maintenance mode: " + (config.maintenanceMode ? "enabled" : "disabled"), false);
        return 1;
    }

    private static int verify(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            return fail(context, DISABLED);
        }
        IdentitySnapshot.Link link = bridge.snapshot().links().get(player.getUUID());
        if (link != null) {
            reply(context, "Your Minecraft account is linked to Discord.", false);
            return 1;
        }
        String invite = bridge.invite();
        StringBuilder message = new StringBuilder("Your Minecraft account is not linked to Discord yet.");
        if (bridge.config().verificationRequired) {
            message.append("\nThis server requires verification: reconnect to receive a code, then run /verify <code> in our Discord.");
        }
        if (invite != null && !invite.isBlank()) {
            message.append("\nDiscord: ").append(invite);
        }
        reply(context, message.toString(), false);
        return 0;
    }

    private static int discord(CommandContext<CommandSourceStack> context) {
        Bridge bridge = RuntimeBridge.bridge();
        if (bridge == null) {
            return fail(context, DISABLED);
        }
        String invite = bridge.invite();
        if (invite == null || invite.isBlank()) {
            return fail(context, "No Discord invite is configured.");
        }
        context.getSource().sendSuccess(() -> ChatFormat.invite(invite.strip()), false);
        return 1;
    }

    private static boolean isOperator(CommandSourceStack source) {
        //? if >=1.21.11 {
        /*return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER);
        *///?} else {
        return source.hasPermission(2);
        //?}
    }

    private static void reply(CommandContext<CommandSourceStack> context, String text, boolean broadcast) {
        context.getSource().sendSuccess(() -> Component.literal(text).withStyle(ChatFormatting.GRAY), broadcast);
    }

    private static int fail(CommandContext<CommandSourceStack> context, String text) {
        context.getSource().sendFailure(Component.literal(text));
        return 0;
    }
}
