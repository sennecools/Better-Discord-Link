package com.betterdiscordlink.minecraft;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Optional Better UI bridge for Discord chat lines that can be edited and reacted to; server thread only. */
final class BetterUiChat {
    static final String API = "com.senne.betterui.DiscordBridge";
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");

    private record Api(MethodHandle chat, MethodHandle edit, MethodHandle reactions) {
    }

    private final Api api;
    private boolean failureLogged;

    private BetterUiChat(Api api) {
        this.api = api;
    }

    static BetterUiChat load() {
        return load(API);
    }

    static BetterUiChat load(String className) {
        try {
            Class<?> owner = Class.forName(className, false, BetterUiChat.class.getClassLoader());
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Api found = new Api(
                    lookup.findStatic(owner, "sendChat", MethodType.methodType(
                            boolean.class, ServerPlayer.class, String.class, Component.class, int.class)),
                    lookup.findStatic(owner, "sendEdit", MethodType.methodType(
                            void.class, ServerPlayer.class, String.class, Component.class)),
                    lookup.findStatic(owner, "sendReactions", MethodType.methodType(
                            void.class, ServerPlayer.class, String.class, List.class, List.class)));
            LOGGER.info("Better UI Discord chat integration enabled");
            return new BetterUiChat(found);
        } catch (ClassNotFoundException e) {
            LOGGER.debug("Better UI Discord chat bridge is not installed");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.warn("Better UI is installed but its Discord chat API is incompatible; integration disabled", e);
        }
        return new BetterUiChat(null);
    }

    /** True when Better UI delivered the line; on false the caller still has to send it as a normal chat line. */
    boolean sendChat(ServerPlayer player, String messageId, Component line, int bodyIndex) {
        if (api == null || messageId == null) {
            return false;
        }
        try {
            return (boolean) api.chat().invokeExact(player, messageId, line, bodyIndex);
        } catch (Throwable t) {
            failed(t);
            return false;
        }
    }

    void sendEdit(ServerPlayer player, String messageId, Component content) {
        if (api == null) {
            return;
        }
        try {
            api.edit().invokeExact(player, messageId, content);
        } catch (Throwable t) {
            failed(t);
        }
    }

    void sendReactions(ServerPlayer player, String messageId, List<String> emoji, List<Integer> counts) {
        if (api == null) {
            return;
        }
        try {
            api.reactions().invokeExact(player, messageId, emoji, counts);
        } catch (Throwable t) {
            failed(t);
        }
    }

    private void failed(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) {
            throw error;
        }
        if (!failureLogged) {
            failureLogged = true;
            LOGGER.warn("Better UI Discord chat call failed; new messages fall back to normal chat", failure);
        }
    }
}
