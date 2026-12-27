package com.betterdiscordlink.minecraft;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Optional Better UI bridge for updatable chat lines; sendLocalChat and sendLink belong to the server thread. */
final class BetterUiChat {
    static final String API = "com.senne.betterui.DiscordBridge";
    // Better UI logs an error for every longer line it is asked to name.
    static final int MAX_LOCAL_TEXT = 256;
    static final int MAX_LOCAL_MESSAGES = 512;
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");

    private record Api(MethodHandle chat, MethodHandle edit, MethodHandle reactions) {
    }

    private record LocalApi(MethodHandle chat, MethodHandle link) {
    }

    private final Api api;
    private final LocalApi localApi;
    private final Map<String, Set<UUID>> localRecipients = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<UUID>> eldest) {
            return size() > MAX_LOCAL_MESSAGES;
        }
    };
    private volatile boolean failureLogged;

    private BetterUiChat(Api api, LocalApi localApi) {
        this.api = api;
        this.localApi = localApi;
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
            LocalApi local = loadLocal(lookup, owner);
            LOGGER.info("Better UI Discord chat integration enabled");
            return new BetterUiChat(found, local);
        } catch (ClassNotFoundException e) {
            LOGGER.debug("Better UI Discord chat bridge is not installed");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.warn("Better UI is installed but its Discord chat API is incompatible; integration disabled", e);
        }
        return new BetterUiChat(null, null);
    }

    private static LocalApi loadLocal(MethodHandles.Lookup lookup, Class<?> owner) {
        MethodType type = MethodType.methodType(
                void.class, ServerPlayer.class, String.class, String.class, String.class);
        try {
            return new LocalApi(lookup.findStatic(owner, "sendLocalChat", type),
                    lookup.findStatic(owner, "sendLink", type.dropParameterTypes(3, 4)));
        } catch (ReflectiveOperationException e) {
            LOGGER.info("This Better UI version cannot link Minecraft chat lines to their Discord messages");
            return null;
        }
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

    /** Names a chat line the player already received, so that {@link #sendLink} can refer to it. */
    void sendLocalChat(ServerPlayer player, String localMessageId, String senderName, String text) {
        if (localApi == null || text.length() > MAX_LOCAL_TEXT) {
            return;
        }
        try {
            localApi.chat().invokeExact(player, localMessageId, senderName, text);
            localRecipients.computeIfAbsent(localMessageId, id -> new HashSet<>()).add(player.getUUID());
        } catch (Throwable t) {
            failed(t);
        }
    }

    /** Links a line to its Discord message, once and only for a player that {@link #sendLocalChat} named it to. */
    void sendLink(ServerPlayer player, String localMessageId, String discordMessageId) {
        Set<UUID> recipients = localRecipients.get(localMessageId);
        if (recipients == null || !recipients.remove(player.getUUID())) {
            return;
        }
        try {
            localApi.link().invokeExact(player, localMessageId, discordMessageId);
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
