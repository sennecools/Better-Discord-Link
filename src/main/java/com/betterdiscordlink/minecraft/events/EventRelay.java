package com.betterdiscordlink.minecraft.events;

import com.betterdiscordlink.minecraft.RuntimeBridge;
import com.mojang.brigadier.CommandDispatcher;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
//? if >=1.21.11 {
/*import net.minecraft.world.level.gamerules.GameRules;
*///?} else {
import net.minecraft.world.level.GameRules;
//?}
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Loader-neutral sink for game events: guards every call so a bridge failure never reaches the game. */
public final class EventRelay {

    private static final Logger LOG = LoggerFactory.getLogger("betterdiscordlink");

    private EventRelay() {
    }

    public static void start(MinecraftServer server, Path configDirectory, String loader) {
        guard("start", () -> RuntimeBridge.start(server, configDirectory, loader, server.getServerVersion()));
    }

    public static void started() {
        guard("started", RuntimeBridge::started);
    }

    public static void stopping() {
        guard("stopping", RuntimeBridge::stopping);
    }

    public static void stopped() {
        guard("stopped", RuntimeBridge::stopped);
    }

    public static void commands(CommandDispatcher<CommandSourceStack> dispatcher) {
        guard("register", () -> RuntimeBridge.register(dispatcher));
    }

    public static void players(List<ServerPlayer> players) {
        guard("players", () -> RuntimeBridge.players(players));
    }

    public static void join(ServerPlayer player) {
        guard("join", () -> RuntimeBridge.join(player));
    }

    public static void leave(ServerPlayer player) {
        guard("leave", () -> RuntimeBridge.leave(player));
    }

    public static void chat(ServerPlayer player, String text) {
        guard("chat", () -> RuntimeBridge.chat(player, text));
    }

    public static void death(ServerPlayer player, DamageSource source) {
        guard("death", () -> {
            if (showDeathMessages(player)) {
                RuntimeBridge.death(player, source.getLocalizedDeathMessage(player).getString());
            }
        });
    }

    public static void advancement(ServerPlayer player, AdvancementHolder advancement) {
        guard("advancement", () -> {
            DisplayInfo display = advancement.value().display().orElse(null);
            if (!shouldRelayAdvancement(advancement.id().toString(), display,
                    announceAdvancements(player), RuntimeBridge.visibleAdvancementsOnly())) {
                return;
            }
            RuntimeBridge.advancement(player, display.getTitle().getString(), display.getDescription().getString());
        });
    }

    static boolean shouldRelayAdvancement(String id, DisplayInfo display, boolean gamerule, boolean visibleOnly) {
        if (display == null || !display.shouldAnnounceChat() || !gamerule) {
            return false;
        }
        return !visibleOnly || (!display.isHidden() && !isRecipeAdvancement(id));
    }

    static boolean isRecipeAdvancement(String id) {
        int colon = id.indexOf(':');
        String path = colon < 0 ? id : id.substring(colon + 1);
        return path.startsWith("recipes/");
    }

    private static boolean showDeathMessages(ServerPlayer player) {
        //? if >=1.21.11 {
        /*return gameRules(player).get(GameRules.SHOW_DEATH_MESSAGES);
        *///?} else {
        return gameRules(player).getBoolean(GameRules.RULE_SHOWDEATHMESSAGES);
        //?}
    }

    private static boolean announceAdvancements(ServerPlayer player) {
        //? if >=1.21.11 {
        /*return gameRules(player).get(GameRules.SHOW_ADVANCEMENT_MESSAGES);
        *///?} else {
        return gameRules(player).getBoolean(GameRules.RULE_ANNOUNCE_ADVANCEMENTS);
        //?}
    }

    private static GameRules gameRules(ServerPlayer player) {
        //? if >=1.21.6 {
        /*return player.level().getGameRules();
        *///?} else {
        return player.serverLevel().getGameRules();
        //?}
    }

    public static void guard(String what, Action action) {
        try {
            action.run();
        } catch (Exception | LinkageError e) {
            LOG.error("Better Discord Link failed handling '{}'", what, e);
        }
    }

    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }
}
