package com.betterdiscordlink.minecraft;

import com.betterdiscordlink.bridge.Bridge;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Sends inbound chat to the players from its own thread, in order of arrival, so that it never waits for a slow tick. */
final class ChatDelivery implements AutoCloseable {
    static final String THREAD_NAME = "BetterDiscordLink-Chat";
    private static final Logger LOGGER = LoggerFactory.getLogger("betterdiscordlink");
    private static final int CLOSE_TIMEOUT_SECONDS = 2;

    /** The parts of chat that only the server thread may do; neither method waits for it. */
    interface ServerThread {
        void log(Component line);

        /** Links a line that was written in the game after its local broadcast; done always runs afterwards. */
        void link(String localMessageId, String messageId, Runnable done);
    }

    private final Bridge bridge;
    private final BetterUiChat betterUi;
    private final OnlinePlayers online;
    private final ServerThread server;
    // Updates per message that still has to be linked; used by the chat thread only.
    private final Map<String, List<Runnable>> awaitingLink = new HashMap<>();
    private final ExecutorService thread = Executors.newSingleThreadExecutor(task -> {
        Thread created = new Thread(task, THREAD_NAME);
        created.setDaemon(true);
        return created;
    });
    private volatile boolean closed;

    ChatDelivery(Bridge bridge, BetterUiChat betterUi, OnlinePlayers online, ServerThread server) {
        this.bridge = bridge;
        this.betterUi = betterUi;
        this.online = online;
        this.server = server;
    }

    void receive(String type, JsonObject data) {
        execute(() -> deliver(type, data));
    }

    private void execute(Runnable task) {
        try {
            thread.execute(() -> {
                if (closed) {
                    return;
                }
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOGGER.error("Better Discord Link chat delivery failed", e);
                }
            });
        } catch (RejectedExecutionException e) {
            LOGGER.debug("Dropping chat that arrived during shutdown");
        }
    }

    private void deliver(String type, JsonObject data) {
        switch (type) {
            case "chat.discord" -> {
                if (!bridge.globalEnabled()) {
                    return;
                }
                String messageId = DiscordUpdates.messageId(data);
                ChatFormat.DiscordLine chat = ChatFormat.discordLine(data);
                forGlobalPlayers(player -> {
                    if (!betterUi.sendChat(player, messageId, chat.line(), chat.bodyIndex())) {
                        player.sendSystemMessage(chat.line());
                    }
                });
                server.log(chat.line());
                WebsiteChat.publishDiscord(data, bridge.config().serverId);
            }
            case "chat.edit" -> {
                String messageId = DiscordUpdates.messageId(data);
                Component content = DiscordUpdates.edit(data);
                if (messageId != null && content != null) {
                    afterLink(messageId, () -> forGlobalPlayers(player -> betterUi.sendEdit(player, messageId, content)));
                }
            }
            case "chat.reactions" -> {
                String messageId = DiscordUpdates.messageId(data);
                DiscordUpdates.Reactions reactions = DiscordUpdates.reactions(data);
                if (messageId != null && reactions != null) {
                    afterLink(messageId, () -> forGlobalPlayers(player ->
                            betterUi.sendReactions(player, messageId, reactions.emoji(), reactions.counts())));
                }
            }
            case "chat.linked" -> {
                String messageId = DiscordUpdates.messageId(data);
                if (messageId != null) {
                    awaitingLink.putIfAbsent(messageId, new ArrayList<>());
                    server.link(ChatFormat.string(data, "localMessageId"), messageId, () -> execute(() -> linked(messageId)));
                }
            }
            case "chat.remote" -> {
                Component line = ChatFormat.remote(data);
                forGlobalPlayers(player -> player.sendSystemMessage(line));
                server.log(line);
            }
            default -> throw new IllegalArgumentException("Not a chat message: " + type);
        }
    }

    // The client ignores an update to a line that it cannot match to a Discord message yet.
    private void afterLink(String messageId, Runnable update) {
        List<Runnable> waiting = awaitingLink.get(messageId);
        if (waiting == null) {
            update.run();
        } else {
            waiting.add(update);
        }
    }

    private void linked(String messageId) {
        List<Runnable> waiting = awaitingLink.remove(messageId);
        if (waiting != null) {
            waiting.forEach(Runnable::run);
        }
    }

    private void forGlobalPlayers(Consumer<ServerPlayer> action) {
        for (ServerPlayer player : online.list()) {
            if (closed) {
                return;
            }
            try {
                // The connection knows about a disconnect before the server thread handles it.
                if (player.connection.isAcceptingMessages() && bridge.global(player.getUUID())) {
                    action.accept(player);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Could not send chat to {}", player.getUUID(), e);
            }
        }
    }

    /** Nothing is sent after this returns, unless a send hangs for longer than the timeout. */
    @Override
    public void close() {
        closed = true;
        thread.shutdown();
        try {
            if (!thread.awaitTermination(CLOSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("Chat delivery did not finish within {} seconds", CLOSE_TIMEOUT_SECONDS);
                thread.shutdownNow();
            }
        } catch (InterruptedException e) {
            thread.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
